import arc.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.audio.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.graphics.*;
import mindustry.mod.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.ui.fragments.*;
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
        ForkQoL.consumeItemBars = true;
        ForkQoL.liquidBarDetails = true;
        ForkQoL.compactPowerDisplay = true;
        ForkQoL.balancedAudio = true;
        ForkQoL.muteOnBackground = true;
        ForkQoL.flashTaskbarOnEnd = true;
        ForkQoL.buildingHealthBarNumbers = true;
        ForkQoL.hideDecorativeBlocks = true;
        ForkQoL.placeItemRanges = true;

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
            assertFalse(ForkQoL.consumeItemBars);
            assertFalse(ForkQoL.liquidBarDetails);
            assertFalse(ForkQoL.compactPowerDisplay);
            assertFalse(ForkQoL.balancedAudio);
            assertFalse(ForkQoL.muteOnBackground);
            assertFalse(ForkQoL.flashTaskbarOnEnd);
            assertFalse(ForkQoL.buildingHealthBarNumbers);
            assertFalse(ForkQoL.unitItemBar);
            assertFalse(ForkQoL.hideDecorativeBlocks);
            assertFalse(ForkQoL.placeItemRanges);
            assertFalse(ForkQoL.multiWaveSkip);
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
            ForkQoL.consumeItemBars = true;
            ForkQoL.liquidBarDetails = true;
            ForkQoL.compactPowerDisplay = true;
            ForkQoL.balancedAudio = true;
            ForkQoL.muteOnBackground = true;
            ForkQoL.flashTaskbarOnEnd = true;
            ForkQoL.buildingHealthBarNumbers = true;
            ForkQoL.unitItemBar = true;
            ForkQoL.hideDecorativeBlocks = false;
            ForkQoL.placeItemRanges = true;
            ForkQoL.multiWaveSkip = true;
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
            assertTrue(ForkQoL.shouldDrawHoveredUnitRange(allyUnit, Team.sharded));
            assertTrue(ForkQoL.shouldDrawHoveredUnitRange(enemyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawHoveredUnitRange(null, Team.sharded));

            ForkQoL.enemyHoverInfo = false;
            assertTrue(ForkQoL.canInspectUnit(allyUnit, Team.sharded));
            assertFalse(ForkQoL.canInspectUnit(enemyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawEnemyUnitRange(enemyUnit, Team.sharded));
            assertTrue(ForkQoL.shouldDrawHoveredUnitRange(allyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawHoveredUnitRange(enemyUnit, Team.sharded));

            ForkQoL.enemyHoverInfo = true;
            Vars.state.rules.fog = true;
            Vars.fogControl.resetFog();
            assertFalse(ForkQoL.canInspectUnit(enemyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawEnemyUnitRange(enemyUnit, Team.sharded));
            assertTrue(ForkQoL.shouldDrawHoveredUnitRange(allyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawHoveredUnitRange(enemyUnit, Team.sharded));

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
            assertTrue(mindustry.ui.fragments.PlacementFragment.shouldHighlightSpectated(friendlyUnit),
                "Player-controlled units must also receive sticker highlights (no player exemption)");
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
            assertEquals(9f, mindustry.ui.fragments.PlacementFragment.heldStickerCornerGap(5f, 4f), 1e-5f);
            assertTrue(mindustry.ui.fragments.PlacementFragment.heldStickerCornerGap(5f, 4f) > 5f);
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
            assertNull(fragment.stickerSpectatedTarget());

            // 5. Sticker spectate / focus highlight tracking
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
                    assertEquals(b2, fragment.stickerSpectatedTarget());

                    // Moving camera away from building clears building highlight
                    Core.camera.position.add(32f, 0f);
                    assertNull(fragment.stickerSpectatedTarget());

                    // Focusing locked unit starts spectating & highlights unit
                    var u2 = UnitTypes.dagger.spawn(Team.sharded, 112f, 112f);
                    mindustry.gen.Groups.updatePooling();
                    fragment.lockTarget(u2);
                    fragment.focusLockedTarget();
                    assertEquals(u2, fragment.stickerSpectatedTarget());
                    assertEquals(u2, Vars.control.input.spectating);

                    // Clearing spectating clears highlight; clearLock also clears spectating
                    Vars.control.input.spectating = null;
                    assertNull(fragment.stickerSpectatedTarget());
                    fragment.focusLockedTarget();
                    assertEquals(u2, fragment.stickerSpectatedTarget());
                    fragment.clearLock();
                    assertNull(fragment.stickerSpectatedTarget());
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

            // Jumping to processor keeps stickered target, pans camera, and highlights processor
            if(Vars.control != null && Vars.control.input != null){
                var unit = UnitTypes.dagger.spawn(Team.sharded, 32f, 32f);
                mindustry.gen.Groups.updatePooling();
                assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetHeaderInteractive(fragment, unit));
                fragment.lockTarget(unit);
                assertTrue(mindustry.ui.fragments.PlacementFragment.isTargetHeaderInteractive(fragment, unit));
                assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetHeaderInteractive(fragment, proc));
                assertTrue(fragment.focusProcessor(proc));
                assertEquals(unit, fragment.lockedTarget());
                assertEquals(proc, fragment.stickerSpectatedTarget());
                assertEquals(proc.x, Core.camera.position.x, 0.01f);
                assertEquals(proc.y, Core.camera.position.y, 0.01f);

                // Screenshake offset should not count as moving the camera away from target
                assertFalse(mindustry.ui.fragments.PlacementFragment.isCameraAwayFrom(proc.x + 6f, proc.y - 4f, 6f, -4f, proc.x, proc.y));
                assertTrue(mindustry.ui.fragments.PlacementFragment.isCameraAwayFrom(proc.x + 32f, proc.y, 0f, 0f, proc.x, proc.y));

                // Moving camera away clears processor highlight but keeps unit stickered
                Core.camera.position.add(32f, 0f);
                assertNull(fragment.stickerSpectatedTarget());
                assertEquals(unit, fragment.lockedTarget());

                // Clicking sticker body focuses unit again
                fragment.focusLockedTarget();
                assertEquals(unit, fragment.stickerSpectatedTarget());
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
            assertEquals("MindustryS", props.getProperty("category.fork_qol.name"));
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
            assertEquals(9f, mindustry.ui.fragments.PlacementFragment.heldStickerCornerGap(5f, 4f), 1e-5f);
            assertTrue(mindustry.ui.fragments.PlacementFragment.heldStickerCornerGap(5f, 4f) > 5f);
        }catch(ReflectiveOperationException e){
            throw new RuntimeException(e);
        }finally{
            fragment.clearLock();
            ForkQoL.hideDecorativeBlocks = prevHide;
            Vars.state.rules.editor = prevEditor;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testPlacementResourceRanges(){
        var rings = new arc.struct.Seq<ForkQoL.PlacementRangeRing>();

        ForkQoL.collectExtraPlacementRanges(Blocks.mender, rings);
        assertEquals(1, rings.size);
        assertEquals(((mindustry.world.blocks.defense.MendProjector)Blocks.mender).range + 20f, rings.get(0).range, 1e-4f);
        assertEquals(Items.silicon.color, rings.get(0).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.mendProjector, rings);
        assertEquals(1, rings.size);
        assertEquals(((mindustry.world.blocks.defense.MendProjector)Blocks.mendProjector).range + 50f, rings.get(0).range, 1e-4f);
        assertEquals(Items.phaseFabric.color, rings.get(0).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.overdriveProjector, rings);
        assertEquals(1, rings.size);
        assertEquals(((mindustry.world.blocks.defense.OverdriveProjector)Blocks.overdriveProjector).range + 20f, rings.get(0).range, 1e-4f);
        assertEquals(Items.phaseFabric.color, rings.get(0).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.overdriveDome, rings);
        assertEquals(0, rings.size);

        ForkQoL.collectExtraPlacementRanges(Blocks.forceProjector, rings);
        assertEquals(1, rings.size);
        assertEquals(((mindustry.world.blocks.defense.ForceProjector)Blocks.forceProjector).radius + 80f, rings.get(0).range, 1e-4f);
        assertEquals(Items.phaseFabric.color, rings.get(0).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.duo, rings);
        assertEquals(1, rings.size);
        assertEquals(((mindustry.world.blocks.defense.turrets.Turret)Blocks.duo).range + 16f, rings.get(0).range, 1e-4f);
        assertEquals(Items.graphite.color, rings.get(0).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.breach, rings);
        float breachBase = ((mindustry.world.blocks.defense.turrets.Turret)Blocks.breach).range;
        assertEquals(2, rings.size);
        assertEquals(breachBase + 40f, rings.get(0).range, 1e-4f);
        assertEquals(Items.tungsten.color, rings.get(0).color);
        assertEquals(breachBase + 56f, rings.get(1).range, 1e-4f);
        assertEquals(Items.carbide.color, rings.get(1).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.sublimate, rings);
        assertEquals(1, rings.size);
        assertEquals(((mindustry.world.blocks.defense.turrets.Turret)Blocks.sublimate).range + 70f, rings.get(0).range, 1e-4f);
        assertEquals(Liquids.cyanogen.color, rings.get(0).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.titan, rings);
        float titanBase = ((mindustry.world.blocks.defense.turrets.Turret)Blocks.titan).range;
        assertEquals(2, rings.size);
        assertEquals(titanBase + 8f, rings.get(0).range, 1e-4f);
        assertEquals(Items.oxide.color, rings.get(0).color);
        assertEquals(titanBase + 80f, rings.get(1).range, 1e-4f);
        assertEquals(Items.carbide.color, rings.get(1).color);

        ForkQoL.collectExtraPlacementRanges(Blocks.disperse, rings);
        float disperseBase = ((mindustry.world.blocks.defense.turrets.Turret)Blocks.disperse).range;
        assertEquals(2, rings.size);
        assertEquals(disperseBase - 120f, rings.get(0).range, 1e-4f);
        assertTrue(rings.get(0).range > 0f);
        assertEquals(Items.thorium.color, rings.get(0).color);
        assertEquals(disperseBase + 24f, rings.get(1).range, 1e-4f);
        assertEquals(Items.surgeAlloy.color, rings.get(1).color);
    }

    @Test
    public void testCompactWaveHudAndMultiWaveSkip(){
        assertEquals("0:00", ForkQoL.formatCompactWaveTimer(0f));
        assertEquals("0:00", ForkQoL.formatCompactWaveTimer(-120f));
        assertEquals("0:10", ForkQoL.formatCompactWaveTimer(600f));
        assertEquals("1:05", ForkQoL.formatCompactWaveTimer(3900f));

        assertTrue(ForkQoL.canSkipWave(true, true, true, 12, true, 3, 10, true));
        assertFalse(ForkQoL.canSkipWave(true, true, true, 12, false, 3, 10, false));
        assertFalse(ForkQoL.canSkipWave(true, true, true, 0, true, 3, 10, false));
        assertTrue(ForkQoL.canSkipWave(true, true, true, 0, false, 3, 10, false));
        assertFalse(ForkQoL.canSkipWave(true, true, true, 0, false, 11, 10, true));
        assertFalse(ForkQoL.canSkipWave(true, true, true, 5, true, 10, 10, true));
        assertTrue(ForkQoL.canSkipWave(true, true, true, 5, true, 9, 10, true));
        assertFalse(ForkQoL.canSkipWave(false, true, true, 0, false, 1, 0, true));
        assertFalse(ForkQoL.canSkipWave(true, false, true, 0, false, 1, 0, true));
        assertFalse(ForkQoL.canSkipWave(true, true, false, 0, false, 1, 0, true));

        Seq<mindustry.game.SpawnGroup> spawns = new Seq<>();
        mindustry.game.SpawnGroup groundGroup = new mindustry.game.SpawnGroup(UnitTypes.dagger);
        groundGroup.begin = 0;
        groundGroup.end = 10;
        groundGroup.unitAmount = 2;
        spawns.add(groundGroup);

        mindustry.game.SpawnGroup bossGroup = new mindustry.game.SpawnGroup(UnitTypes.horizon);
        bossGroup.begin = 0;
        bossGroup.end = 10;
        bossGroup.unitAmount = 1;
        bossGroup.effect = StatusEffects.boss;
        spawns.add(bossGroup);

        mindustry.game.SpawnGroup pinnedGroup = new mindustry.game.SpawnGroup(UnitTypes.nova);
        pinnedGroup.begin = 0;
        pinnedGroup.end = 10;
        pinnedGroup.unitAmount = 2;
        pinnedGroup.spawn = 123;
        spawns.add(pinnedGroup);

        ForkQoL.WaveSummary sum = ForkQoL.summarizeWave(spawns, 0, 3, 2, 1.5f);
        assertTrue(sum.hasBoss);
        // dagger: round(2*1.5)*3 = 9; horizon boss: (int)(1*1.5)*2 = 2; nova pinned: round(2*1.5)*1 = 3 -> total 14
        assertEquals(14, sum.totalUnits);

        mindustry.ui.Bar bar = new mindustry.ui.Bar(() -> "10/10", () -> arc.graphics.Color.white, () -> 1f).fontScale(0.68f);
        assertNotNull(bar);
        assertEquals(14f / 19f, mindustry.ui.Bar.computePatchScale(14f, 19f), 1e-5f);
        assertEquals(1f, mindustry.ui.Bar.computePatchScale(20f, 19f), 1e-5f);
        assertEquals(1f, mindustry.ui.Bar.computePatchScale(14f, 0f), 1e-5f);

        var bundleFile = Core.files.internal("bundles/bundle.properties");
        assertTrue(bundleFile.exists());
        java.util.Properties props = new java.util.Properties();
        try(var reader = bundleFile.reader(4096, "UTF-8")){
            props.load(reader);
        }catch(java.io.IOException e){
            throw new RuntimeException(e);
        }
        assertNotNull(props.getProperty("setting.qol.multiwaveskip.name"));
        assertNotNull(props.getProperty("setting.qol.multiwaveskip.description"));
    }

    @Test
    public void testLocalPlayerHoverInfoTarget(){
        mindustry.gen.Player prevPlayer = Vars.player;
        Team prevTeam = prevPlayer != null ? prevPlayer.team() : Team.sharded;
        mindustry.gen.Unit prevUnit = prevPlayer != null && !prevPlayer.dead() ? prevPlayer.unit() : null;
        int prevUnitCap = Vars.state.rules.unitCap;
        mindustry.ui.fragments.PlacementFragment fragment = new mindustry.ui.fragments.PlacementFragment();
        try{
            Vars.world.resize(16, 16);
            Vars.state.rules.unitCap = Math.max(Vars.state.rules.unitCap, 10);
            if(Vars.player == null){
                Vars.player = mindustry.gen.Player.create();
            }
            Vars.player.team(Team.sharded);
            mindustry.gen.Unit localUnit = UnitTypes.alpha.spawn(Team.sharded, 64f, 64f);
            Vars.player.unit(localUnit);
            mindustry.gen.Groups.updatePooling();
            Vars.state.teams.updateTeamStats();

            assertTrue(localUnit.isLocal());
            assertTrue(localUnit.displayable());
            assertSame(localUnit, fragment.hoveredWorldTarget(64f, 64f));
        }finally{
            if(prevPlayer != null){
                if(prevUnit != null){
                    prevPlayer.unit(prevUnit);
                }else{
                    prevPlayer.clearUnit();
                }
                prevPlayer.team(prevTeam);
            }
            Vars.player = prevPlayer;
            Vars.state.rules.unitCap = prevUnitCap;
            mindustry.gen.Groups.clear();
            Vars.state.teams.updateTeamStats();
        }
    }

    @Test
    public void testUnitInfoStatusDisplayHelpers(){
        assertEquals("Inf", mindustry.ui.ConsumeBars.formatUnitStatusDuration(StatusEffects.boss, 1f));
        assertEquals("0:10", mindustry.ui.ConsumeBars.formatUnitStatusDuration(StatusEffects.overclock, 600f));
        assertEquals("Inf", mindustry.ui.ConsumeBars.formatUnitStatusDuration(StatusEffects.overclock, 400000f));
        assertEquals("", mindustry.ui.ConsumeBars.formatUnitStatusDuration(StatusEffects.overclock, 0f));

        Seq<mindustry.type.StatusEffect> out = new Seq<>();
        try{
            Vars.world.resize(16, 16);
            mindustry.gen.Unit unit = UnitTypes.alpha.spawn(Team.sharded, 64f, 64f);
            mindustry.gen.Groups.updatePooling();

            mindustry.ui.ConsumeBars.collectVisibleUnitStatuses(unit, out);
            assertTrue(out.isEmpty());

            unit.apply(StatusEffects.overclock, 600f);
            unit.apply(StatusEffects.boss, 1f);
            unit.apply(StatusEffects.none, 600f);
            unit.update();

            mindustry.ui.ConsumeBars.collectVisibleUnitStatuses(unit, out);
            assertTrue(out.contains(StatusEffects.overclock));
            assertTrue(out.contains(StatusEffects.boss));
            assertFalse(out.contains(StatusEffects.none));
        }finally{
            mindustry.gen.Groups.clear();
        }
    }

    @Test
    public void testWaveBoardSummaryAndFormatting(){
        assertEquals("0", ForkQoL.formatCompactHp(0f));
        assertEquals("850", ForkQoL.formatCompactHp(850f));
        assertEquals("4.2k", ForkQoL.formatCompactHp(4200f));
        assertEquals("1.2m", ForkQoL.formatCompactHp(1_200_000f));

        assertEquals("[scarlet]HP[] [white]4.2k[]\n[lightgray]+14.8k[]", ForkQoL.formatWaveHpSummary(4200f, 14800f));
        assertEquals("[scarlet]HP[] [white]4.2k[]", ForkQoL.formatWaveHpSummary(4200f, 0f));
        assertEquals("[scarlet]HP[] [white]0[]\n[lightgray]+14.8k[]", ForkQoL.formatWaveHpSummary(0f, 14800f));
        assertEquals("", ForkQoL.formatWaveHpSummary(0f, 0f));

        assertEquals("[white]3[][lightgray]+8[]", ForkQoL.formatWaveUnitCounts(3, 8));
        assertEquals("[white]1[]", ForkQoL.formatWaveUnitCounts(1, 0));
        assertEquals("[white]0[][lightgray]+4[]", ForkQoL.formatWaveUnitCounts(0, 4));
        assertEquals("[white]999[][lightgray]+999[]", ForkQoL.formatWaveUnitCounts(999, 999));
        assertEquals("[white]0[][lightgray]+999[]", ForkQoL.formatWaveUnitCounts(0, 999));

        assertTrue(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.alpha));
        assertTrue(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.beta));
        assertTrue(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.gamma));
        assertTrue(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.evoke));
        assertTrue(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.incite));
        assertTrue(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.emanate));
        assertFalse(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.dagger));
        assertFalse(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.flare));
        assertFalse(ForkQoL.isWaveInfoIgnoredUnit(UnitTypes.stell));
        assertEquals("", ForkQoL.formatWaveUnitCounts(0, 0));

        Seq<mindustry.game.SpawnGroup> spawns = new Seq<>();
        mindustry.game.SpawnGroup daggers = new mindustry.game.SpawnGroup(UnitTypes.dagger);
        daggers.begin = 0;
        daggers.end = 10;
        daggers.unitAmount = 4;
        spawns.add(daggers);

        mindustry.game.SpawnGroup bossHorizons = new mindustry.game.SpawnGroup(UnitTypes.horizon);
        bossHorizons.begin = 0;
        bossHorizons.end = 10;
        bossHorizons.unitAmount = 1;
        bossHorizons.effect = StatusEffects.boss;
        spawns.add(bossHorizons);

        mindustry.game.SpawnGroup ignoredGamma = new mindustry.game.SpawnGroup(UnitTypes.gamma);
        ignoredGamma.begin = 0;
        ignoredGamma.end = 10;
        ignoredGamma.unitAmount = 3;
        spawns.add(ignoredGamma);

        mindustry.game.SpawnGroup ignoredEmanate = new mindustry.game.SpawnGroup(UnitTypes.emanate);
        ignoredEmanate.begin = 0;
        ignoredEmanate.end = 10;
        ignoredEmanate.unitAmount = 2;
        spawns.add(ignoredEmanate);

        ForkQoL.WaveSummary next = ForkQoL.summarizeWave(spawns, 0, 2, 1, 1f);
        assertTrue(next.hasBoss);
        assertEquals(UnitTypes.horizon, next.groups.get(0).type);

        try{
            Vars.world.resize(16, 16);
            mindustry.gen.Unit d1 = UnitTypes.dagger.spawn(Team.crux, 40f, 40f);
            d1.health = 100f;
            d1.shield = 50f;
            mindustry.gen.Unit d2 = UnitTypes.dagger.spawn(Team.crux, 48f, 48f);
            d2.health = 80f;
            mindustry.gen.Unit m1 = UnitTypes.mace.spawn(Team.crux, 56f, 56f);
            m1.health = 500f;
            mindustry.gen.Unit a1 = UnitTypes.alpha.spawn(Team.crux, 60f, 60f);
            a1.health = 150f;
            mindustry.gen.Unit e1 = UnitTypes.evoke.spawn(Team.crux, 64f, 64f);
            e1.health = 450f;
            mindustry.gen.Groups.updatePooling();

            Seq<mindustry.gen.Unit> active = new Seq<>();
            active.add(d1, d2, m1);
            active.add(a1, e1);

            ForkQoL.WaveBoardSummary board = ForkQoL.buildWaveBoard(active, next);
            assertTrue(board.hasBoss);
            assertEquals(730f, board.activeHp, 1e-3f);
            assertEquals(next.totalHp + next.totalShield, board.nextHp, 1e-3f);
            assertEquals(3, board.entries.size);
            // Boss horizon comes first
            assertEquals(UnitTypes.horizon, board.entries.get(0).type);
            assertEquals(0, board.entries.get(0).activeCount);
            assertEquals(1, board.entries.get(0).nextCount);

            // Dagger merges active=2 and next=8
            var daggerEntry = board.entries.find(e -> e.type == UnitTypes.dagger);
            assertNotNull(daggerEntry);
            assertEquals(2, daggerEntry.activeCount);
            assertEquals(8, daggerEntry.nextCount);
            assertEquals(230f, daggerEntry.activeHp, 1e-3f);

            // Active-only (final wave: null next)
            ForkQoL.WaveBoardSummary finalBoard = ForkQoL.buildWaveBoard(active, null);
            assertFalse(finalBoard.hasBoss);
            assertEquals(0f, finalBoard.nextHp, 1e-3f);
            assertEquals(2, finalBoard.entries.size);

            // Between waves (0 active)
            ForkQoL.WaveBoardSummary betweenBoard = ForkQoL.buildWaveBoard(null, next);
            assertTrue(betweenBoard.hasBoss);
            assertEquals(0f, betweenBoard.activeHp, 1e-3f);
            assertEquals(2, betweenBoard.entries.size);

            // Unit tier inference (Serpulo + Erekir)
            assertEquals(1, ForkQoL.unitTier(UnitTypes.dagger));
            assertEquals(2, ForkQoL.unitTier(UnitTypes.mace));
            assertEquals(3, ForkQoL.unitTier(UnitTypes.fortress));
            assertEquals(3, ForkQoL.unitTier(UnitTypes.quasar));
            assertEquals(4, ForkQoL.unitTier(UnitTypes.scepter));
            assertEquals(5, ForkQoL.unitTier(UnitTypes.reign));
            assertEquals(1, ForkQoL.unitTier(UnitTypes.flare));
            assertEquals(2, ForkQoL.unitTier(UnitTypes.horizon));
            assertEquals(3, ForkQoL.unitTier(UnitTypes.zenith));
            assertEquals(3, ForkQoL.unitTier(UnitTypes.mega));
            assertEquals(5, ForkQoL.unitTier(UnitTypes.eclipse));
            assertEquals(1, ForkQoL.unitTier(UnitTypes.risso));
            assertEquals(5, ForkQoL.unitTier(UnitTypes.omura));
            assertEquals(1, ForkQoL.unitTier(UnitTypes.stell));
            assertEquals(2, ForkQoL.unitTier(UnitTypes.locus));
            assertEquals(3, ForkQoL.unitTier(UnitTypes.precept));
            assertEquals(4, ForkQoL.unitTier(UnitTypes.vanquish));
            assertEquals(5, ForkQoL.unitTier(UnitTypes.conquer));
            assertEquals(1, ForkQoL.unitTier(UnitTypes.elude));
            assertEquals(2, ForkQoL.unitTier(UnitTypes.avert));
            assertEquals(3, ForkQoL.unitTier(UnitTypes.obviate));
            assertEquals(4, ForkQoL.unitTier(UnitTypes.quell));
            assertEquals(5, ForkQoL.unitTier(UnitTypes.disrupt));

            // Global maxTier=5: strict Col1=T5, Col2=T4; Air->Naval->Ground packed upward; all T1-T3 merged into lowTiers
            ForkQoL.WaveBoardSummary domainBoard = new ForkQoL.WaveBoardSummary();
            for(UnitType t : new UnitType[]{
                UnitTypes.flare, UnitTypes.eclipse, UnitTypes.zenith, UnitTypes.mega,
                UnitTypes.risso,
                UnitTypes.dagger, UnitTypes.reign, UnitTypes.scepter, UnitTypes.vela, UnitTypes.fortress
            }){
                var e = new ForkQoL.WaveUnitEntry(t);
                e.nextCount = 2;
                e.nextHp = t.health * 2f;
                domainBoard.entries.add(e);
            }
            ForkQoL.WaveDomainRows grouped = ForkQoL.groupWaveBoardByDomain(domainBoard);
            assertEquals(5, grouped.maxTier);
            // Naval has only T1 (no T5/T4), so topRows has Air + Ground (packed upward)
            assertEquals(2, grouped.topRows.size);
            assertEquals("Air", grouped.topRows.get(0).name);
            assertNotNull(grouped.topRows.get(0).col1);
            assertEquals(5, grouped.topRows.get(0).col1.tier);
            assertNull(grouped.topRows.get(0).col2); // strict T4 column stays empty

            assertEquals("Ground", grouped.topRows.get(1).name);
            assertNotNull(grouped.topRows.get(1).col1);
            assertEquals(5, grouped.topRows.get(1).col1.tier);
            assertNotNull(grouped.topRows.get(1).col2);
            assertEquals(4, grouped.topRows.get(1).col2.tier);
            assertEquals(2, grouped.topRows.get(1).col2.units.size); // scepter + vela merged
            assertEquals(4, grouped.topRows.get(1).col2.nextCount);

            assertFalse(grouped.lowTiers.isEmpty());
            assertEquals(1, grouped.lowTiers.minTier);
            assertEquals(3, grouped.lowTiers.maxTier);
            assertEquals("T1-3", grouped.lowTiers.tierRangeLabel());
            assertEquals(6, grouped.lowTiers.units.size);
            assertEquals(12, grouped.lowTiers.nextCount);

            // Skipped tier case: T5 + T3 + T1 -> Col2 is null, T3 & T1 both in lowTiers ("T1-3")
            ForkQoL.WaveBoardSummary skippedBoard = new ForkQoL.WaveBoardSummary();
            for(UnitType t : new UnitType[]{UnitTypes.eclipse, UnitTypes.fortress, UnitTypes.dagger}){
                var e = new ForkQoL.WaveUnitEntry(t);
                e.nextCount = 1;
                skippedBoard.entries.add(e);
            }
            ForkQoL.WaveDomainRows skippedGrouped = ForkQoL.groupWaveBoardByDomain(skippedBoard);
            assertEquals(1, skippedGrouped.topRows.size);
            assertNull(skippedGrouped.topRows.get(0).col2);
            assertEquals("T1-3", skippedGrouped.lowTiers.tierRangeLabel());

            // Single low tier case: T4 + T2 -> "T2"
            ForkQoL.WaveBoardSummary singleLowBoard = new ForkQoL.WaveBoardSummary();
            for(UnitType t : new UnitType[]{UnitTypes.scepter, UnitTypes.mace}){
                var e = new ForkQoL.WaveUnitEntry(t);
                e.nextCount = 2;
                singleLowBoard.entries.add(e);
            }
            ForkQoL.WaveDomainRows singleLowGrouped = ForkQoL.groupWaveBoardByDomain(singleLowBoard);
            assertEquals("T2", singleLowGrouped.lowTiers.tierRangeLabel());
            assertEquals("[accent]T2[] [white]0[][lightgray]+2[]", ForkQoL.formatLowTierRow(singleLowGrouped.lowTiers));
        }finally{
            mindustry.gen.Groups.clear();
        }
    }

    @Test
    void testCampaignAndMultiplayerCustomSaveAndLoad(){
        Sector sector = SectorPresets.groundZero.sector;
        Saves.SaveSlot prevSectorSave = sector.save;
        mindustry.net.Net prevNet = Vars.net;
        mindustry.core.NetClient prevNetClient = Vars.netClient;
        Saves saves = new Saves();
        Saves.SaveSlot custom = null;
        Saves.SaveSlot mpSlot = null;
        Saves.SaveSlot mpNullSlot = null;
        try{
            Vars.net = new mindustry.net.Net(new mindustry.net.Net.NetProvider(){
                @Override public void connectClient(String ip, int port, Runnable success){}
                @Override public void sendClient(Object object, boolean reliable){}
                @Override public void disconnectClient(){}
                @Override public void discoverServers(arc.func.Cons<mindustry.net.Host> callback, Runnable done){}
                @Override public void pingHost(String address, int port, arc.func.Cons<mindustry.net.Host> valid, arc.func.Cons<Exception> failed){}
                @Override public void hostServer(int port){}
                @Override public Iterable<? extends mindustry.net.NetConnection> getConnections(){ return arc.struct.Seq.with(); }
                @Override public void closeServer(){}
            });
            Vars.netClient = new mindustry.core.NetClient();
            Vars.net.reset();
            Vars.logic.reset();

            var tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();
            Vars.world.tile(8, 8).setBlock(Blocks.coreShard, Team.sharded);

            Vars.state.rules.sector = sector;
            Vars.state.rules.planet = Planets.serpulo;
            Vars.state.rules.winWave = 15;
            Vars.state.rules.waves = true;
            Vars.state.map = new mindustry.maps.Map(StringMap.of("name", "Ground Zero"));
            Vars.state.set(GameState.State.playing);

            // 1. Sector save sets active campaign save and stays hidden from custom save list
            saves.saveSector(sector);
            assertNotNull(sector.save);
            assertSame(sector.save, saves.getCurrent());
            assertTrue(sector.save.isSector());
            assertTrue(sector.save.isHidden());

            // 2. Custom save from campaign strips sector metadata and preserves live campaign state
            custom = saves.addSave("Campaign Test");
            custom.saveCustom();
            assertFalse(custom.isSector());
            assertFalse(custom.isHidden());
            assertNull(custom.meta.rules.sector);
            assertEquals("", custom.meta.tags.get("sectorPreset"));
            assertEquals("Ground Zero", custom.meta.tags.get("mapname"));
            assertSame(sector, Vars.state.rules.sector);
            assertSame(sector.save, saves.getCurrent());

            // 3. Custom save while connected as MP client keeps current == prevCurrent and strips sector
            Vars.net.setClientConnected();
            mpSlot = saves.addSave("MP Test");
            assertFalse(mpSlot.isSector());
            assertNull(mpSlot.meta.rules.sector);
            assertSame(sector.save, saves.getCurrent());

            saves.resetSave();
            mpNullSlot = saves.addSave("MP Null Test");
            assertFalse(mpNullSlot.isSector());
            assertNull(saves.getCurrent());

            Vars.netClient.beginConnecting();
            Vars.netClient.disconnectNoReset();
            assertFalse(Vars.netClient.isConnecting());
            Vars.net.reset();
            assertFalse(Vars.net.active());

            // 4. Loading the custom save from campaign turns it into a standalone custom game
            custom.load();
            assertFalse(Vars.state.isCampaign());
            assertNull(Vars.state.rules.sector);
            assertEquals(Planets.serpulo, Vars.state.rules.planet);
            assertEquals(15, Vars.state.rules.winWave);
            assertEquals("Ground Zero", Vars.state.map.name());
        }finally{
            if(custom != null) custom.delete();
            if(mpSlot != null) mpSlot.delete();
            if(mpNullSlot != null) mpNullSlot.delete();
            if(sector.save != null && sector.save != prevSectorSave){
                sector.save.delete();
            }
            sector.save = prevSectorSave;
            Vars.net.reset();
            Vars.net = prevNet;
            Vars.netClient = prevNetClient;
            Vars.logic.reset();
        }
    }

    @Test
    void testLeftSidebarSettingAndVanillaFallback(){
        boolean prevLeftSidebar = ForkQoL.leftSidebar;
        boolean prevMobile = Vars.mobile;
        try{
            Vars.mobile = false;
            Core.settings.remove("qol.leftsidebar");
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.leftSidebar);
            assertTrue(ForkQoL.isLeftSidebarActive());

            Core.settings.put("qol.leftsidebar", false);
            ForkQoL.syncFromSettings();
            assertFalse(ForkQoL.leftSidebar);
            assertFalse(ForkQoL.isLeftSidebarActive());

            Core.settings.put("qol.leftsidebar", true);
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.isLeftSidebarActive());

            // Disabled on mobile
            Vars.mobile = true;
            assertFalse(ForkQoL.isLeftSidebarActive());
            Vars.mobile = false;

            // Reset to Vanilla Defaults turns it off
            ForkQoL.resetDefaults();
            assertFalse(ForkQoL.leftSidebar);
            assertFalse(Core.settings.getBool("qol.leftsidebar", true));
        }finally{
            Vars.mobile = prevMobile;
            ForkQoL.leftSidebar = prevLeftSidebar;
            Core.settings.put("qol.leftsidebar", prevLeftSidebar);
        }
    }

    @Test
    void testSidebarAlertsClusteringAndPersistence(){
        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.getBuiltIn(SidebarAlerts.AlertKind.blocksDestroyed).triggerValue = 0f;

        // 1. Nearby block destruction clusters into one entry and keeps highest-value block icon/title
        alerts.recordBlockDestroyed(Blocks.conveyor, 100f, 100f);
        assertEquals(0L, alerts.entries.first().flashMillis);
        alerts.recordBlockDestroyed(Blocks.thoriumReactor, 120f, 110f);
        assertEquals(1, alerts.activeCount());
        SidebarAlerts.AlertEntry destroyed = alerts.entries.first();
        assertEquals(SidebarAlerts.AlertKind.blocksDestroyed, destroyed.kind);
        assertEquals(2, destroyed.count);
        assertTrue(destroyed.flashMillis > 0L);
        assertEquals(Blocks.thoriumReactor.localizedName, destroyed.title);
        assertEquals("2 destroyed", destroyed.detail);

        // Distant block destruction creates a separate cluster appended at the end (newer under older)
        alerts.recordBlockDestroyed(Blocks.copperWall, 600f, 600f);
        assertEquals(2, alerts.activeCount());
        assertEquals(Blocks.thoriumReactor.localizedName, alerts.entries.get(0).title);
        assertEquals(Blocks.copperWall.localizedName, alerts.entries.get(1).title);

        // Updating the older cluster updates in-place (preserves original chat position & extends collapsed lifetime)
        alerts.recordBlockDestroyed(Blocks.conveyor, 105f, 105f);
        assertEquals(2, alerts.activeCount());
        assertEquals(Blocks.thoriumReactor.localizedName, alerts.entries.get(0).title);
        assertEquals(3, alerts.entries.get(0).count);
        assertTrue(alerts.entries.get(0).collapsedRemainingSec >= SidebarAlerts.EVENT_COLLAPSED_OVERWRITE_LIFETIME_SEC);
        assertEquals(Blocks.copperWall.localizedName, alerts.entries.get(1).title);

        // 2. Reactor explosion records critical alert and clusters nearby
        alerts.recordReactorExplosion(Blocks.thoriumReactor, 300f, 300f, true);
        alerts.recordReactorExplosion(Blocks.impactReactor, 320f, 310f, true);
        assertEquals(3, alerts.activeCount());
        SidebarAlerts.AlertEntry reactor = alerts.entries.peek();
        assertEquals(SidebarAlerts.AlertKind.reactorExplosion, reactor.kind);
        assertEquals("Reactor \u00D72", reactor.title);
        assertEquals("Exploded", reactor.detail);
        assertTrue(alerts.hasCritical());

        // 3. High-value block filter
        assertFalse(SidebarAlerts.isHighValueBlock(Blocks.conveyor));
        assertFalse(SidebarAlerts.isHighValueBlock(Blocks.copperWall));
        assertTrue(SidebarAlerts.isHighValueBlock(Blocks.thoriumReactor));
        assertTrue(SidebarAlerts.isHighValueBlock(Blocks.coreShard));
        assertTrue(SidebarAlerts.isHighValueBlock(Blocks.spectre));

        // 4. Core item empty tracking: one-time discrete event on >0 -> 0 edge, no combining
        mindustry.world.modules.ItemModule coreItems = new mindustry.world.modules.ItemModule();
        coreItems.set(Items.copper, 4000);
        coreItems.set(Items.lead, 500);
        alerts.updateCoreItemsState(coreItems, 80f, 80f);
        // Full copper does NOT trigger an alert; silicon was never seen so should NOT trigger empty alert
        assertEquals(3, alerts.activeCount());
        assertFalse(alerts.entries.contains(e -> e.kind == SidebarAlerts.AlertKind.coreItemEmpty));

        // Lead drops to 0 -> triggers one-time discrete coreItemEmpty (no flash, non-persistent, natural icon spacing)
        coreItems.set(Items.lead, 0);
        alerts.updateCoreItemsState(coreItems, 80f, 80f);
        SidebarAlerts.AlertEntry emptyEntry = alerts.entries.find(e -> e.kind == SidebarAlerts.AlertKind.coreItemEmpty);
        assertNotNull(emptyEntry);
        assertFalse(emptyEntry.persistentState);
        assertFalse(emptyEntry.equalWidthIcons);
        assertEquals("Empty", emptyEntry.title);
        assertTrue(emptyEntry.items.contains(Items.lead));
        assertEquals(0L, emptyEntry.flashMillis);

        // Repeating same empty set does NOT emit another alert or flash
        alerts.updateCoreItemsState(coreItems, 80f, 80f);
        assertEquals(4, alerts.activeCount());
        assertEquals(0L, emptyEntry.flashMillis);

        // Copper also drops to 0 -> refreshes the SAME Core Empty row in-place with flash (CombineMode.always)
        coreItems.set(Items.copper, 0);
        alerts.updateCoreItemsState(coreItems, 80f, 80f);
        assertEquals(4, alerts.activeCount());
        assertTrue(emptyEntry.items.contains(Items.copper));
        assertTrue(emptyEntry.flashMillis > 0L);

        // Dismiss empty alert; staying at 0 does not re-emit
        int emptyId = emptyEntry.id;
        alerts.dismiss(emptyId);
        assertEquals(3, alerts.activeCount());
        alerts.updateCoreItemsState(coreItems, 80f, 80f);
        assertEquals(3, alerts.activeCount());

        // Clear all dismissible alerts
        alerts.clearDismissible();
        assertEquals(0, alerts.activeCount());
    }

    @Test
    void testSidebarAlertsPowerFilteringClusteringAndSorting(){
        SidebarAlerts alerts = new SidebarAlerts();
        Seq<SidebarAlerts.PowerNetworkSample> samples = new Seq<>();

        // 1. Tiny network (< 5% of 10000/s main network) is ignored; distant qualifying networks stay separate and sort large-to-small
        samples.add(new SidebarAlerts.PowerNetworkSample(200f, 50f, 0f, true, false, 500f, 500f, null));
        samples.add(new SidebarAlerts.PowerNetworkSample(1200f, 1200f, 0f, true, false, 1000f, 1000f, null));
        samples.add(new SidebarAlerts.PowerNetworkSample(3000f, 400f, 45f, false, false, 100f, 100f, null));
        alerts.updatePowerClusters(samples, 10000f);

        assertEquals(2, alerts.activeCount());
        assertEquals("Deficit", alerts.entries.get(0).title);
        assertEquals("Down 45s \u00B7 -400/s", alerts.entries.get(0).detail);
        assertEquals(100f, alerts.entries.get(0).worldX, 0.01f);
        assertEquals(0L, alerts.entries.get(0).flashMillis);
        assertEquals("Blackout", alerts.entries.get(1).title);
        assertEquals("-1.2k/s", alerts.entries.get(1).detail);
        assertEquals(1000f, alerts.entries.get(1).worldX, 0.01f);

        // Routine countdown tick (45s -> 44s, same severity & count) does NOT flash
        samples.set(2, new SidebarAlerts.PowerNetworkSample(3000f, 400f, 44f, false, false, 100f, 100f, null));
        alerts.updatePowerClusters(samples, 10000f);
        assertEquals(0L, alerts.entries.get(0).flashMillis);

        // Escalation (Deficit -> Blackout) DOES flash
        samples.set(2, new SidebarAlerts.PowerNetworkSample(3000f, 400f, 0f, true, false, 100f, 100f, null));
        alerts.updatePowerClusters(samples, 10000f);
        assertTrue(alerts.entries.get(0).flashMillis > 0L);

        // Reset to non-blackout Deficit for clustering test below
        samples.set(2, new SidebarAlerts.PowerNetworkSample(3000f, 400f, 45f, false, false, 100f, 100f, null));
        alerts.updatePowerClusters(samples, 10000f);

        // 2. Nearby failing network within 30 tiles (240px) combines with (100, 100), upgrades severity, and stays sorted first
        samples.add(new SidebarAlerts.PowerNetworkSample(600f, 600f, 20f, false, false, 140f, 140f, null));
        alerts.updatePowerClusters(samples, 10000f);

        assertEquals(2, alerts.activeCount());
        SidebarAlerts.AlertEntry first = alerts.entries.get(0);
        assertEquals("Deficit \u00D72", first.title);
        assertEquals(SidebarAlerts.Severity.warning, first.severity);
        assertEquals("Down 20s \u00B7 -1k/s", first.detail);
        assertEquals(2, first.count);

        // Power alerts always use Icon.power (never block sprites), while sprite-backed block/core alerts use sprites when found
        arc.graphics.g2d.TextureRegion foundTex = new arc.graphics.g2d.TextureRegion(){
            @Override
            public boolean found(){
                return true;
            }
        };
        first.icon = foundTex;
        assertFalse(LeftSidebarFragment.usesSpriteAlertIcon(first));
        SidebarAlerts.AlertEntry blockEntry = new SidebarAlerts.AlertEntry(99, SidebarAlerts.AlertKind.blocksDestroyed, SidebarAlerts.Severity.warning, false);
        blockEntry.icon = foundTex;
        assertTrue(LeftSidebarFragment.usesSpriteAlertIcon(blockEntry));
        SidebarAlerts.AlertEntry coreEmptyEntry = new SidebarAlerts.AlertEntry(100, SidebarAlerts.AlertKind.coreItemEmpty, SidebarAlerts.Severity.warning, true);
        coreEmptyEntry.icon = foundTex;
        assertTrue(LeftSidebarFragment.usesSpriteAlertIcon(coreEmptyEntry));

        // 3. Clearing candidates clears all power alerts
        samples.clear();
        alerts.updatePowerClusters(samples, 10000f);
        assertEquals(0, alerts.activeCount());
    }

    @Test
    void testSidebarAlertsBatteryDrainPredictionSpikeAndRecovery(){
        SidebarAlerts.PowerGraphTracker tracker = new SidebarAlerts.PowerGraphTracker();
        float cap = 100000f;
        float stored = 90000f;

        // Seed initial state
        assertNull(tracker.updateAndEvaluate(0.5f, stored, cap, 1000f, 2000f, 1f, 60, 0f, 0f, null));

        // 1. Drain at -1000/s while ~85s remain (> 60s threshold) -> should NOT alert yet
        for(int i = 0; i < 4; i++){
            stored -= 500f;
            assertNull(tracker.updateAndEvaluate(0.5f, stored, cap, 1000f, 2000f, 1f, 60, 0f, 0f, null));
        }

        // 2. Drain down to 55000 stored (~55s remaining <= 60s) -> triggers alert with "Down in ..."
        for(int i = 0; i < 66; i++){
            stored -= 500f;
            tracker.updateAndEvaluate(0.5f, stored, cap, 1000f, 2000f, 1f, 60, 0f, 0f, null);
        }
        SidebarAlerts.PowerNetworkSample alerting = tracker.updateAndEvaluate(0.5f, stored, cap, 1000f, 2000f, 1f, 60, 0f, 0f, null);
        assertNotNull(alerting);
        assertFalse(alerting.blackout);
        assertTrue(alerting.downSec <= 60f);

        // 3. Brief 1.0s "+1500/s saving spike" -> must NOT clear the alert (window + 3s recovery hold)
        for(int i = 0; i < 2; i++){
            stored += 750f;
            SidebarAlerts.PowerNetworkSample duringSpike = tracker.updateAndEvaluate(0.5f, stored, cap, 3500f, 2000f, 1f, 60, 0f, 0f, null);
            assertNotNull(duringSpike);
        }

        // Resume draining -> recovery timer resets, still alerting
        stored -= 500f;
        assertNotNull(tracker.updateAndEvaluate(0.5f, stored, cap, 1000f, 2000f, 1f, 60, 0f, 0f, null));

        // 4. Genuine recovery (+500/s net charging for >= 3.0s) -> clears alert after 3s hold
        SidebarAlerts.PowerNetworkSample finalSample = null;
        for(int i = 0; i < 12; i++){
            stored += 250f;
            finalSample = tracker.updateAndEvaluate(0.5f, stored, cap, 2500f, 2000f, 1f, 60, 0f, 0f, null);
        }
        assertNull(finalSample);

        // 5. Breaking a battery (capacity & stored drop together) must NOT trigger a false drain alert
        SidebarAlerts.PowerGraphTracker topoTracker = new SidebarAlerts.PowerGraphTracker();
        assertNull(topoTracker.updateAndEvaluate(0.5f, 50000f, 50000f, 1000f, 1000f, 1f, 60, 0f, 0f, null));
        assertNull(topoTracker.updateAndEvaluate(0.5f, 4000f, 4000f, 1000f, 1000f, 1f, 60, 0f, 0f, null));
        assertNull(topoTracker.updateAndEvaluate(0.5f, 4000f, 4000f, 1000f, 1000f, 1f, 60, 0f, 0f, null));
    }

    @Test
    void testLeftSidebarServerOverlayCaptureDedupAndExpiry(){
        assertTrue(LeftSidebarFragment.shouldCaptureServerOverlay(Align.topLeft, 0));
        assertTrue(LeftSidebarFragment.shouldCaptureServerOverlay(Align.left, 8));
        assertTrue(LeftSidebarFragment.shouldCaptureServerOverlay(Align.bottomLeft, 120));
        assertFalse(LeftSidebarFragment.shouldCaptureServerOverlay(Align.topRight, 0));
        assertFalse(LeftSidebarFragment.shouldCaptureServerOverlay(Align.center, 0));
        assertFalse(LeftSidebarFragment.shouldCaptureServerOverlay(Align.top, 0));
        assertFalse(LeftSidebarFragment.shouldCaptureServerOverlay(Align.topLeft, 400));

        LeftSidebarFragment sidebar = new LeftSidebarFragment();
        sidebar.putServerOverlay("Lower box", null, 2f, Align.topLeft, 200, 8, 0, 0);
        sidebar.putServerOverlay("Upper box", null, 2f, Align.topLeft, 120, 8, 0, 0);
        assertEquals(2, sidebar.getServerOverlays().size);
        assertEquals("Upper box", sidebar.getServerOverlays().get(0).text);
        assertEquals("Lower box", sidebar.getServerOverlays().get(1).text);

        // Unnamed popup refresh updates text in-place and resets duration without duplicating
        sidebar.putServerOverlay("Upper box v2", null, 5f, Align.topLeft, 120, 8, 0, 0);
        assertEquals(2, sidebar.getServerOverlays().size);
        assertEquals("Upper box v2", sidebar.getServerOverlays().get(0).text);
        assertEquals(5f, sidebar.getServerOverlays().get(0).remainingSec, 1e-4f);

        // ID'd popup + infinite duration + explicit removal
        sidebar.putServerOverlay("Pinned HUD", "hud1", Float.MAX_VALUE, Align.topLeft, 80, 4, 0, 0);
        assertEquals(3, sidebar.getServerOverlays().size);
        assertEquals("Pinned HUD", sidebar.getServerOverlays().get(0).text);

        sidebar.tickServerOverlays(2.5f);
        assertEquals(2, sidebar.getServerOverlays().size); // "Lower box" (2s) expired

        sidebar.tickServerOverlays(3.0f);
        assertEquals(1, sidebar.getServerOverlays().size); // "Upper box v2" expired; infinite "hud1" remains
        assertEquals("hud1", sidebar.getServerOverlays().get(0).id);

        sidebar.removeServerOverlay("hud1");
        assertEquals(0, sidebar.getServerOverlays().size);

        // Periodic 1.0s refresh jitter within grace period must NOT blink out or swap sibling order
        sidebar.putServerOverlay("First card", "slotA", 1.0f, Align.topLeft, 100, 8, 0, 0);
        sidebar.putServerOverlay("Second card", "slotB", 5.0f, Align.topLeft, 100, 8, 0, 0);
        assertEquals("slotA", sidebar.getServerOverlays().get(0).id);
        assertEquals("slotB", sidebar.getServerOverlays().get(1).id);

        // Packet arrives 200ms late (1.2s elapsed for a 1.0s popup): still present during grace window
        sidebar.tickServerOverlays(1.2f);
        assertEquals(2, sidebar.getServerOverlays().size);
        assertEquals("slotA", sidebar.getServerOverlays().get(0).id);
        sidebar.putServerOverlay("First card v2", "slotA", 1.0f, Align.topLeft, 100, 8, 0, 0);
        assertEquals(2, sidebar.getServerOverlays().size);
        assertEquals("First card v2", sidebar.getServerOverlays().get(0).text);
        assertEquals("slotA", sidebar.getServerOverlays().get(0).id);

        // Even if slotA genuinely expires past grace and later returns, it restores its original vertical slot
        sidebar.tickServerOverlays(1.0f + LeftSidebarFragment.ServerOverlayEntry.REFRESH_GRACE_SEC + 0.1f);
        assertEquals(1, sidebar.getServerOverlays().size);
        assertEquals("slotB", sidebar.getServerOverlays().get(0).id);
        sidebar.putServerOverlay("First card returned", "slotA", 2.0f, Align.topLeft, 100, 8, 0, 0);
        assertEquals(2, sidebar.getServerOverlays().size);
        assertEquals("slotA", sidebar.getServerOverlays().get(0).id);
        assertEquals("slotB", sidebar.getServerOverlays().get(1).id);
    }

    @Test
    void testSidebarAlertsServerOverlayBlockedClusteringAndDismiss(){
        SidebarAlerts alerts = new SidebarAlerts();

        alerts.recordServerOverlayBlocked("id:hud", "[accent]Server Stats[]\nWave 5");
        assertEquals(1, alerts.activeCount());
        SidebarAlerts.AlertEntry entry = alerts.entries.get(0);
        assertEquals(SidebarAlerts.AlertKind.serverOverlayBlocked, entry.kind);
        assertEquals(SidebarAlerts.Severity.info, entry.severity);
        assertFalse(entry.persistentState);
        assertEquals("Overlay Blocked", entry.title);
        assertEquals("Server Stats Wave 5", entry.detail);

        // Repeated refresh of the same key does not increment count or duplicate
        int verBefore = alerts.version();
        alerts.recordServerOverlayBlocked("id:hud", "[accent]Server Stats[]\nWave 5");
        assertEquals(1, alerts.activeCount());
        assertEquals(verBefore, alerts.version());

        // Second distinct overlay key increments count
        alerts.recordServerOverlayBlocked("hudText", "Welcome to Community Server");
        assertEquals(1, alerts.activeCount());
        assertEquals("Overlay Blocked \u00D72", alerts.entries.get(0).title);
        assertEquals(2, alerts.entries.get(0).count);

        // Dismiss suppresses already-blocked keys
        alerts.dismiss(alerts.entries.get(0).id);
        assertEquals(0, alerts.activeCount());
        alerts.recordServerOverlayBlocked("id:hud", "Server Stats");
        alerts.recordServerOverlayBlocked("hudText", "Welcome");
        assertEquals(0, alerts.activeCount());

        // A brand-new key still triggers an alert; empty preview omits redundant detail
        alerts.recordServerOverlayBlocked("pos:10:0:0:0:0", "");
        assertEquals(1, alerts.activeCount());
        assertEquals("Overlay Blocked", alerts.entries.get(0).title);
        assertEquals("", alerts.entries.get(0).detail);

        alerts.clearBlockedOverlayAlert();
        assertEquals(0, alerts.activeCount());

        assertEquals("0s ago", SidebarAlerts.formatAgo(0L));
        assertEquals("45s ago", SidebarAlerts.formatAgo(45_500L));
        assertEquals("2m ago", SidebarAlerts.formatAgo(135_000L));
        assertEquals("3h ago", SidebarAlerts.formatAgo(3L * 3600_000L + 500_000L));
    }

    @Test
    void testLeftSidebarMergedChronologicalFeedAndExpiry(){
        LeftSidebarFragment sidebar = new LeftSidebarFragment();
        sidebar.alerts.rules.getBuiltIn(SidebarAlerts.AlertKind.blocksDestroyed).triggerValue = 0f;

        // Add 8 chats (> vanilla 5 limit) and interleave an alert chronologically
        sidebar.addCollapsedChat("Chat 1", 1000L);
        sidebar.addCollapsedChat("Chat 2", 2000L);
        sidebar.alerts.recordBlockDestroyed(Blocks.thoriumReactor, 100f, 100f);
        sidebar.alerts.entries.get(0).triggeredMillis = 2500L;
        for(int i = 3; i <= 8; i++){
            sidebar.addCollapsedChat("Chat " + i, i * 1000L);
        }

        assertEquals(8, sidebar.getCollapsedChats().size);
        Seq<Object> merged = sidebar.buildMergedFeedChronological();
        assertEquals(9, merged.size);
        assertEquals("Chat 1", ((LeftSidebarFragment.CollapsedChatEntry)merged.get(0)).message);
        assertEquals("Chat 2", ((LeftSidebarFragment.CollapsedChatEntry)merged.get(1)).message);
        assertTrue(merged.get(2) instanceof SidebarAlerts.AlertEntry);
        assertEquals("Chat 3", ((LeftSidebarFragment.CollapsedChatEntry)merged.get(3)).message);
        assertEquals("Chat 8", ((LeftSidebarFragment.CollapsedChatEntry)merged.get(8)).message);

        // Age Chat 1 & Chat 2 past lifetime while keeping Chat 3..8 alive
        for(int i = 2; i < sidebar.getCollapsedChats().size; i++){
            sidebar.getCollapsedChats().get(i).remainingSec += 4f;
        }
        sidebar.tickCollapsedChats(LeftSidebarFragment.CollapsedChatEntry.LIFETIME_SEC + 0.5f);
        assertEquals(6, sidebar.getCollapsedChats().size);

        // Now Alert moves to the top (index 0) because older chats above it dissipated
        Seq<Object> afterExpiry = sidebar.buildMergedFeedChronological();
        assertEquals(7, afterExpiry.size);
        assertTrue(afterExpiry.get(0) instanceof SidebarAlerts.AlertEntry);
        assertEquals("Chat 3", ((LeftSidebarFragment.CollapsedChatEntry)afterExpiry.get(1)).message);
        assertEquals("Chat 8", ((LeftSidebarFragment.CollapsedChatEntry)afterExpiry.get(6)).message);

        // One-time event alerts fade off the collapsed HUD after 10s while remaining in Alerts tab
        sidebar.alerts.tickCollapsedEventAlerts(SidebarAlerts.EVENT_COLLAPSED_LIFETIME_SEC + 0.5f);
        assertEquals(1, sidebar.alerts.activeCount());
        assertFalse(sidebar.alerts.hasVisibleCollapsed());
        assertEquals(6, sidebar.buildMergedFeedChronological().size); // only Chat 3..8 remain on collapsed HUD

        // Persistent alerts (e.g. powerDeficit) stay visible on the collapsed HUD even after 30s
        sidebar.alerts.updatePowerClusters(Seq.with(new SidebarAlerts.PowerNetworkSample(2000f, 500f, 30f, false, false, 64f, 64f, null)), 2000f);
        sidebar.alerts.tickCollapsedEventAlerts(30f);
        assertTrue(sidebar.alerts.hasVisibleCollapsed());
        assertEquals(7, sidebar.buildMergedFeedChronological().size);

        // Re-triggering the faded one-time cluster brings it back onto the collapsed HUD for 10s
        sidebar.alerts.recordBlockDestroyed(Blocks.thoriumReactor, 102f, 102f);
        assertEquals(8, sidebar.buildMergedFeedChronological().size);

        // History retention pruning: old one-time alerts are pruned past retentionMinutes, persistent stays, Forever keeps all
        long now = sidebar.alerts.clock.simNowMs() + 10L * 60_000L;
        sidebar.alerts.pruneExpiredHistory(now, ForkQoL.ALERT_HISTORY_FOREVER);
        assertEquals(2, sidebar.alerts.activeCount());
        sidebar.alerts.pruneExpiredHistory(now, 5);
        assertEquals(1, sidebar.alerts.activeCount());
        assertEquals(SidebarAlerts.AlertKind.powerDeficit, sidebar.alerts.entries.get(0).kind);
    }

    @Test
    void testSnapshotExponentialRetention(){
        long base = 180_000L; // 3 minutes
        Seq<SnapshotManager.SnapshotEntry> list = new Seq<>();
        for(int i = 0; i < 12; i++){
            long ts = 1_000_000L + i * base;
            list.add(new SnapshotManager.SnapshotEntry(
                "s" + i,
                "custom-test",
                Vars.tmpDirectory.child("s" + i + ".msav"),
                Vars.tmpDirectory.child("s" + i + ".png"),
                ts,
                (i + 1L) * base,
                i + 1,
                false,
                false,
                "TestMap",
                i == 2 // pin s2
            ));
        }

        // 11 unpinned, maxUnpinned = 8 -> 3 victims chosen from older tail, never s2 (pinned) and never newest 5 unpinned (s7..s11)
        Seq<SnapshotManager.SnapshotEntry> victims = SnapshotManager.selectPruneVictims(list, 8, base);
        assertEquals(3, victims.size);
        for(SnapshotManager.SnapshotEntry v : victims){
            assertFalse(v.pinned, "Pinned snapshot must never be pruned");
            assertTrue(v.wave <= 7, "Newest 5 unpinned snapshots (W8..W12) must be protected, got W" + v.wave);
        }

        // maxUnpinned = 5 protects exactly newest 5 unpinned, pruning all older unpinned
        Seq<SnapshotManager.SnapshotEntry> victims5 = SnapshotManager.selectPruneVictims(list, 5, base);
        assertEquals(6, victims5.size);
        for(SnapshotManager.SnapshotEntry v : victims5){
            assertFalse(v.pinned);
            assertTrue(v.wave <= 7);
        }

        // Duplicate playtimes in tail should prune first
        Seq<SnapshotManager.SnapshotEntry> dupes = new Seq<>();
        for(int i = 0; i < 7; i++){
            long pt = (i == 1 || i == 2) ? 300_000L : i * base;
            dupes.add(new SnapshotManager.SnapshotEntry(
                "d" + i, "custom-test",
                Vars.tmpDirectory.child("d" + i + ".msav"),
                Vars.tmpDirectory.child("d" + i + ".png"),
                1_000_000L + i * 1000L, pt, i + 1, false, false, "TestMap", false
            ));
        }
        Seq<SnapshotManager.SnapshotEntry> dupeVictims = SnapshotManager.selectPruneVictims(dupes, 6, base);
        assertEquals(1, dupeVictims.size);
        assertEquals("d1", dupeVictims.get(0).id);
    }

    @Test
    void testSnapshotDeferredLinearTruncation() throws Exception{
        arc.files.Fi prevSnapDir = Vars.snapshotDirectory;
        boolean prevAuto = ForkQoL.autoSnapshots;
        int prevMax = ForkQoL.snapshotMaxCount;
        try{
            Vars.snapshotDirectory = Vars.tmpDirectory.child("snap-test-trunc-" + Time.millis());
            Vars.snapshotDirectory.mkdirs();
            ForkQoL.autoSnapshots = true;
            ForkQoL.snapshotMaxCount = 15;

            Vars.world.loadMap(Vars.maps.defaultMaps().first());
            Vars.state.rules.sector = null;
            Vars.state.rules.waves = true;
            Vars.state.set(mindustry.core.GameState.State.playing);
            if(Vars.control != null && Vars.control.saves != null){
                Vars.control.saves.resetSave();
            }

            SnapshotManager mgr = new SnapshotManager();
            try{
                Events.fire(new mindustry.game.EventType.WorldLoadEvent());

                Vars.state.wave = 1;
                assertTrue(mgr.takeSnapshot(true));
                Thread.sleep(5);
                Vars.state.wave = 2;
                assertTrue(mgr.takeSnapshot(true));
                Thread.sleep(5);
                Vars.state.wave = 3;
                assertTrue(mgr.takeSnapshot(true));
                Thread.sleep(5);
                Vars.state.wave = 4;
                assertTrue(mgr.takeSnapshot(true));
                mgr.awaitPendingWrites();

                assertEquals(4, mgr.getEntries().size);
                SnapshotManager.SnapshotEntry w2 = mgr.getEntries().get(1);
                SnapshotManager.SnapshotEntry w3 = mgr.getEntries().get(2);
                SnapshotManager.SnapshotEntry w4 = mgr.getEntries().get(3);
                mgr.togglePin(w3); // Pin W3 so it survives truncation

                // Rewind to W2: W4 is marked pending-replace, W3 is pinned (not marked), nothing deleted yet
                // LIVE insertion index should be 2 (right after W2, before W3)
                assertEquals(4, mgr.getCurrentInsertionIndex());
                mgr.rewind(w2);
                assertEquals(4, mgr.getEntries().size);
                assertEquals(2, mgr.getCurrentInsertionIndex());
                assertSame(w2, mgr.getCurrentAnchorEntry());
                assertFalse(mgr.isPendingReplace(w2));
                assertFalse(mgr.isPendingReplace(w3));
                assertTrue(mgr.isPendingReplace(w4));

                // Deleting W2 keeps LIVE positioned between W1 and W3 (index 1)
                mgr.deleteSnapshot(w2);
                assertEquals(3, mgr.getEntries().size);
                assertEquals(1, mgr.getCurrentInsertionIndex());

                // Taking first new snapshot on rewound timeline truncates W4 while keeping W1, W3(pinned), and new W2b,
                // and returns LIVE insertion index to the end (entries.size)
                assertTrue(mgr.takeSnapshot(true));
                mgr.awaitPendingWrites();
                assertEquals(3, mgr.getEntries().size);
                assertFalse(mgr.getEntries().contains(w4, true));
                assertTrue(mgr.getEntries().contains(w3, true));
                assertFalse(mgr.isPendingReplace(mgr.getEntries().peek()));
                assertEquals(mgr.getEntries().size, mgr.getCurrentInsertionIndex());
                assertNull(mgr.getCurrentAnchorEntry());
                for(arc.files.Fi child : Vars.snapshotDirectory.child(mgr.getActiveGroup()).list()){
                    assertFalse(child.name().endsWith(".tmp"), "No temp files should remain: " + child.name());
                }
            }finally{
                mgr.dispose();
            }
        }finally{
            if(Vars.snapshotDirectory != null && Vars.snapshotDirectory.exists()){
                Vars.snapshotDirectory.deleteDirectory();
            }
            Vars.snapshotDirectory = prevSnapDir;
            ForkQoL.autoSnapshots = prevAuto;
            ForkQoL.snapshotMaxCount = prevMax;
            Vars.logic.reset();
            Vars.state.set(mindustry.core.GameState.State.menu);
        }
    }

    @Test
    void testSnapshotGroupKeysAndSandboxCleanup() throws Exception{
        arc.files.Fi prevSnapDir = Vars.snapshotDirectory;
        boolean prevAuto = ForkQoL.autoSnapshots;
        try{
            Vars.snapshotDirectory = Vars.tmpDirectory.child("snap-test-grp-" + Time.millis());
            Vars.snapshotDirectory.mkdirs();
            ForkQoL.autoSnapshots = true;

            Vars.world.loadMap(Vars.maps.defaultMaps().first());
            if(Vars.control != null && Vars.control.saves != null){
                Vars.control.saves.resetSave();
            }
            Vars.state.rules.sector = null;
            Vars.state.rules.infiniteResources = true; // sandbox mode
            Vars.state.set(mindustry.core.GameState.State.playing);

            // Persist a custom-* directory to ensure sandbox cleanup doesn't touch it
            arc.files.Fi customKeep = Vars.snapshotDirectory.child("custom-KeepMe");
            customKeep.mkdirs();
            customKeep.child("dummy.txt").writeString("keep");

            SnapshotManager mgr = new SnapshotManager();
            try{
                // Entering sandbox via StateChangeEvent (even with attackMode + infiniteResources) binds immediately
                Vars.state.rules.attackMode = true;
                Vars.state.set(mindustry.core.GameState.State.menu);
                Vars.state.set(mindustry.core.GameState.State.playing);
                String sandboxGroup = mgr.getActiveGroup();
                assertNotNull(sandboxGroup);
                assertTrue(sandboxGroup.startsWith("sandbox-"));
                assertEquals(0, mgr.getEntries().size);

                assertTrue(mgr.takeSnapshot(true));
                mgr.awaitPendingWrites();
                assertEquals(1, mgr.getEntries().size);
                assertTrue(Vars.snapshotDirectory.child(sandboxGroup).exists());

                // Exit to menu cleans up unpinned sandbox snapshots while preserving custom-*
                Vars.state.set(mindustry.core.GameState.State.menu);
                mgr.awaitPendingWrites();
                assertFalse(Vars.snapshotDirectory.child(sandboxGroup).exists());
                assertTrue(customKeep.exists());

                // Entering a second sandbox session starts clean and taking a snapshot does NOT resurrect old snapshots;
                // pinning a snapshot in sandbox preserves ONLY that pinned snapshot across exit
                Vars.state.set(mindustry.core.GameState.State.playing);
                String sandboxGroup2 = mgr.getActiveGroup();
                assertNotNull(sandboxGroup2);
                assertEquals(sandboxGroup, sandboxGroup2);
                assertEquals(0, mgr.getEntries().size);

                assertTrue(mgr.takeSnapshot(true)); // s1 (will be pinned)
                Thread.sleep(5);
                assertTrue(mgr.takeSnapshot(true)); // s2 (unpinned)
                mgr.awaitPendingWrites();
                assertEquals(2, mgr.getEntries().size);
                SnapshotManager.SnapshotEntry pinnedSnap = mgr.getEntries().get(0);
                SnapshotManager.SnapshotEntry unpinnedSnap = mgr.getEntries().get(1);
                mgr.togglePin(pinnedSnap);
                mgr.awaitPendingWrites();

                Vars.state.set(mindustry.core.GameState.State.menu);
                mgr.awaitPendingWrites();
                assertTrue(pinnedSnap.file.exists(), "Pinned sandbox snapshot must survive exit cleanup");
                assertFalse(unpinnedSnap.file.exists(), "Unpinned sandbox snapshot must be cleared on exit");

                // Re-entering sandbox restores only the pinned snapshot
                Vars.state.set(mindustry.core.GameState.State.playing);
                assertEquals(1, mgr.getEntries().size);
                assertTrue(mgr.getEntries().get(0).pinned);
            }finally{
                mgr.dispose();
            }

            // Verify group key resolution for custom non-sandbox
            Vars.state.rules.attackMode = false;
            Vars.state.rules.infiniteResources = false;
            Vars.state.set(mindustry.core.GameState.State.playing);
            assertTrue(SnapshotManager.resolveGroupKey().startsWith("custom-"));
        }finally{
            if(Vars.snapshotDirectory != null && Vars.snapshotDirectory.exists()){
                Vars.snapshotDirectory.deleteDirectory();
            }
            Vars.snapshotDirectory = prevSnapDir;
            ForkQoL.autoSnapshots = prevAuto;
            Vars.logic.reset();
            Vars.state.set(mindustry.core.GameState.State.menu);
        }
    }

    @Test
    void testCopyWithStrippedSector() throws Exception{
        arc.files.Fi src = Vars.tmpDirectory.child("strip-src-" + Time.millis() + ".msav");
        arc.files.Fi dst = Vars.tmpDirectory.child("strip-dst-" + Time.millis() + ".msav");
        try{
            Vars.world.loadMap(Vars.maps.defaultMaps().first());
            Vars.state.rules.sector = mindustry.content.Planets.serpulo.sectors.first();
            Vars.state.set(mindustry.core.GameState.State.playing);

            mindustry.io.SaveOptions opts = new mindustry.io.SaveOptions();
            opts.skipCampaignFlush = true;
            mindustry.io.SaveIO.save(src, opts);
            mindustry.io.SaveMeta srcMeta = mindustry.io.SaveIO.getMeta(src);
            assertNotNull(srcMeta.rules.sector);

            mindustry.io.SaveIO.copyWithStrippedSector(src, dst);
            assertTrue(mindustry.io.SaveIO.isSaveValid(dst));
            mindustry.io.SaveMeta dstMeta = mindustry.io.SaveIO.getMeta(dst);
            assertNull(dstMeta.rules.sector);
            assertEquals("", dstMeta.tags.get("sectorPreset", ""));
        }finally{
            if(src.exists()) src.delete();
            if(dst.exists()) dst.delete();
            Vars.state.rules.sector = null;
            Vars.logic.reset();
            Vars.state.set(mindustry.core.GameState.State.menu);
        }
    }

    @Test
    void testSnapshotSettingsAndForcedPauseHelper(){
        boolean prevAuto = ForkQoL.autoSnapshots;
        int prevInt = ForkQoL.snapshotIntervalMin;
        int prevMax = ForkQoL.snapshotMaxCount;
        int prevRet = ForkQoL.snapshotRetentionDays;
        boolean prevForced = ForkQoL.gameOverForcedPause;
        boolean prevAfter = Vars.state.afterGameOver;
        boolean prevWon = Vars.state.won;
        var prevSector = Vars.state.rules.sector;
        try{
            Core.settings.put("qol.autosnapshots", true);
            Core.settings.put("qol.snapshotintervalmin", 7);
            Core.settings.put("qol.snapshotmaxcount", 22);
            Core.settings.put("qol.snapshotretentiondays", 10);
            Core.settings.put("qol.gameoverforcedpause", true);
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.autoSnapshots);
            assertEquals(7, ForkQoL.snapshotIntervalMin);
            assertEquals(22, ForkQoL.snapshotMaxCount);
            assertEquals(10, ForkQoL.snapshotRetentionDays);
            assertTrue(ForkQoL.gameOverForcedPause);

            Vars.state.rules.sector = null;
            Vars.state.afterGameOver = true;
            Vars.state.won = false;
            assertTrue(ForkQoL.isForcedPauseGameOver());

            Vars.state.won = true;
            assertFalse(ForkQoL.isForcedPauseGameOver());

            ForkQoL.resetDefaults();
            assertFalse(ForkQoL.autoSnapshots);
            assertFalse(ForkQoL.gameOverForcedPause);
            assertEquals(3, ForkQoL.snapshotIntervalMin);
            assertEquals(15, ForkQoL.snapshotMaxCount);
            assertEquals(14, ForkQoL.snapshotRetentionDays);
        }finally{
            Vars.state.afterGameOver = prevAfter;
            Vars.state.won = prevWon;
            Vars.state.rules.sector = prevSector;
            Core.settings.put("qol.autosnapshots", prevAuto);
            Core.settings.put("qol.snapshotintervalmin", prevInt);
            Core.settings.put("qol.snapshotmaxcount", prevMax);
            Core.settings.put("qol.snapshotretentiondays", prevRet);
            Core.settings.put("qol.gameoverforcedpause", prevForced);
            ForkQoL.syncFromSettings();
        }
    }

    @Test
    void testSnapshotAgeCleanupSkipsPinned(){
        arc.files.Fi root = Vars.tmpDirectory.child("snap-age-test-" + Time.millis());
        try{
            long now = 2_000_000_000_000L;
            long oldTs = now - 10L * 86_400_000L;
            long freshTs = now - 2L * 86_400_000L;

            arc.files.Fi g1 = root.child("sector-serpulo-15");
            g1.mkdirs();
            arc.files.Fi oldUnpinned = g1.child(oldTs + "_1.msav");
            arc.files.Fi oldUnpinnedPng = g1.child(oldTs + "_1.png");
            arc.files.Fi oldPinned = g1.child(oldTs + "_2.pin.msav");
            arc.files.Fi oldPinnedPng = g1.child(oldTs + "_2.png");
            arc.files.Fi freshUnpinned = g1.child(freshTs + "_3.msav");
            arc.files.Fi freshUnpinnedPng = g1.child(freshTs + "_3.png");
            oldUnpinned.writeString("a");
            oldUnpinnedPng.writeString("a");
            oldPinned.writeString("b");
            oldPinnedPng.writeString("b");
            freshUnpinned.writeString("c");
            freshUnpinnedPng.writeString("c");

            arc.files.Fi gEmptyAfter = root.child("custom-OnlyOld");
            gEmptyAfter.mkdirs();
            gEmptyAfter.child(oldTs + "_9.msav").writeString("d");
            gEmptyAfter.child(oldTs + "_9.png").writeString("d");

            // Never mode deletes nothing
            assertEquals(0, SnapshotManager.pruneExpiredOnDisk(root, now, ForkQoL.SNAPSHOT_RETENTION_NEVER));
            assertTrue(oldUnpinned.exists());

            // 5-day retention deletes expired unpinned + their PNGs + empty group dir, keeps fresh & pinned
            int deleted = SnapshotManager.pruneExpiredOnDisk(root, now, 5);
            assertEquals(2, deleted);
            assertFalse(oldUnpinned.exists());
            assertFalse(oldUnpinnedPng.exists());
            assertTrue(oldPinned.exists());
            assertTrue(oldPinnedPng.exists());
            assertTrue(freshUnpinned.exists());
            assertTrue(freshUnpinnedPng.exists());
            assertFalse(gEmptyAfter.exists());
        }finally{
            if(root.exists()) root.deleteDirectory();
        }
    }

    @Test
    void testObjectiveTimerOwnRowFormatting(){
        assertEquals("[accent]Enemies approaching in\n[lightgray]2:31[]",
            HudFragment.ensureTimerOnOwnRow("[accent]Enemies approaching in [lightgray]2:31[]"));
        assertEquals("[accent]Enemies approaching in\n[lightgray]2:31[]",
            HudFragment.ensureTimerOnOwnRow("[accent]Enemies approaching in\n[lightgray]2:31[]"));
        assertEquals("Wave starts in\n45",
            HudFragment.ensureTimerOnOwnRow("Wave starts in 45"));
    }

    @Test
    void testSubmittedChatEmptyDetection(){
        assertTrue(LeftSidebarFragment.isSubmittedChatEmpty("", ""));
        assertTrue(LeftSidebarFragment.isSubmittedChatEmpty("   ", ""));
        assertTrue(LeftSidebarFragment.isSubmittedChatEmpty("/t ", "/t "));
        assertTrue(LeftSidebarFragment.isSubmittedChatEmpty("/t", "/t "));
        assertFalse(LeftSidebarFragment.isSubmittedChatEmpty("hello", ""));
        assertFalse(LeftSidebarFragment.isSubmittedChatEmpty("/t hello", "/t "));
    }

    @Test
    void testPlaytimeAndSnapshotTimersFreezeWhilePaused() throws Exception{
        arc.files.Fi prevSnapDir = Vars.snapshotDirectory;
        boolean prevAuto = ForkQoL.autoSnapshots;
        int prevInt = ForkQoL.snapshotIntervalMin;
        try{
            Vars.snapshotDirectory = Vars.tmpDirectory.child("snap-pause-test-" + Time.millis());
            Vars.snapshotDirectory.mkdirs();
            ForkQoL.autoSnapshots = true;
            ForkQoL.snapshotIntervalMin = 3;

            // 1. Saves.update() freezes totalPlaytime while paused and doesn't jump on resume
            Saves saves = new Saves();
            Saves.SaveSlot dummySlot = saves.new SaveSlot(Vars.tmpDirectory.child("dummy-slot-" + Time.millis() + ".msav"));
            saves.setCurrent(dummySlot);
            saves.setTotalPlaytime(10_000L);

            Vars.world.loadMap(Vars.maps.defaultMaps().first());
            Vars.state.set(mindustry.core.GameState.State.playing);
            saves.update();
            Thread.sleep(30);
            Vars.state.set(mindustry.core.GameState.State.paused);
            saves.update();
            long ptAtPause = saves.getTotalPlaytime();
            Thread.sleep(60);
            saves.update();
            assertEquals(ptAtPause, saves.getTotalPlaytime(), "Playtime must not advance while paused");
            Vars.state.set(mindustry.core.GameState.State.playing);
            saves.update();
            assertEquals(ptAtPause, saves.getTotalPlaytime(), "Resuming from pause must not jump by paused wall-clock duration");

            // 2. SnapshotManager.update() freezes countdown & playtime while paused
            SnapshotManager mgr = new SnapshotManager();
            try{
                Vars.state.set(mindustry.core.GameState.State.playing);
                Time.delta = 60f; // 1 second
                mgr.update();
                float beforePauseRem = mgr.secondsUntilNextAuto();
                long beforePausePt = mgr.getCurrentPlaytimeMs();

                Vars.state.set(mindustry.core.GameState.State.paused);
                for(int i = 0; i < 5; i++) mgr.update();
                assertEquals(beforePauseRem, mgr.secondsUntilNextAuto(), 0.001f);
                assertEquals(beforePausePt, mgr.getCurrentPlaytimeMs());
            }finally{
                mgr.dispose();
            }

            // 3. Playtime delta formatting handles both past and future entries
            assertEquals("45s ago", SnapshotManager.formatPlaytimeDelta(100_000L, 55_000L));
            assertEquals("+45s", SnapshotManager.formatPlaytimeDelta(55_000L, 100_000L));
            assertEquals("+2m", SnapshotManager.formatPlaytimeDelta(10_000L, 130_000L));
        }finally{
            Time.delta = 1f;
            if(Vars.snapshotDirectory != null && Vars.snapshotDirectory.exists()){
                Vars.snapshotDirectory.deleteDirectory();
            }
            Vars.snapshotDirectory = prevSnapDir;
            ForkQoL.autoSnapshots = prevAuto;
            ForkQoL.snapshotIntervalMin = prevInt;
            Vars.logic.reset();
            Vars.state.set(mindustry.core.GameState.State.menu);
        }
    }

    @Test
    void testCampaignRewindRestoresWave() throws Exception{
        arc.files.Fi prevSnapDir = Vars.snapshotDirectory;
        boolean prevAuto = ForkQoL.autoSnapshots;
        Sector sector = mindustry.content.Planets.serpulo.sectors.first();
        int prevInfoWave = sector.info.wave;
        boolean prevInfoWaves = sector.info.waves;
        boolean prevInfoCore = sector.info.hasCore;
        boolean prevInfoCaptured = sector.info.wasCaptured;
        Saves.SaveSlot prevSectorSave = sector.save;
        try{
            Vars.snapshotDirectory = Vars.tmpDirectory.child("snap-camp-wave-" + Time.millis());
            Vars.snapshotDirectory.mkdirs();
            ForkQoL.autoSnapshots = true;

            Vars.world.loadMap(Vars.maps.defaultMaps().first());
            Vars.state.rules.sector = sector;
            Vars.state.rules.waves = true;
            Vars.state.wave = 3;
            Vars.state.set(mindustry.core.GameState.State.playing);

            SnapshotManager mgr = new SnapshotManager();
            try{
                Events.fire(new mindustry.game.EventType.WorldLoadEvent());
                assertTrue(mgr.takeSnapshot(true));
                mgr.awaitPendingWrites();
                assertEquals(1, mgr.getEntries().size);
                SnapshotManager.SnapshotEntry w3Snap = mgr.getEntries().get(0);
                assertEquals(3, w3Snap.wave);

                // Advance wave & sector.info to wave 8
                Vars.state.wave = 8;
                sector.info.prepare(sector);
                assertEquals(8, sector.info.wave);

            // Rewind back to Wave 3 snapshot: SaveLoadEvent must NOT overwrite state.wave back to 8
                mgr.rewind(w3Snap);
                assertEquals(3, Vars.state.wave, "Campaign rewind must restore wave to 3");
                assertEquals(3, sector.info.wave, "Campaign sector.info.wave must sync to rewound wave 3");
            }finally{
                mgr.dispose();
            }
        }finally{
            sector.info.wave = prevInfoWave;
            sector.info.waves = prevInfoWaves;
            sector.info.hasCore = prevInfoCore;
            sector.info.wasCaptured = prevInfoCaptured;
            sector.save = prevSectorSave;
            if(Vars.snapshotDirectory != null && Vars.snapshotDirectory.exists()){
                Vars.snapshotDirectory.deleteDirectory();
            }
            Vars.snapshotDirectory = prevSnapDir;
            ForkQoL.autoSnapshots = prevAuto;
            Vars.state.rules.sector = null;
            Vars.logic.reset();
            Vars.state.set(mindustry.core.GameState.State.menu);
        }
    }

    @Test
    void testProgressBarFormattingAndDrawableMinSizes(){
        assertEquals("42%  13s", ForkQoL.formatProgressBarText(0.42f, 12.2f));
        assertEquals("65%  3.4s", ForkQoL.formatProgressBarText(0.65f, 3.44f));
        assertEquals("50%", ForkQoL.formatProgressBarText(0.5f, Float.NaN));
        assertEquals("100%", ForkQoL.formatProgressBarText(1f, 0f));

        var chevron0 = mindustry.ui.dialogs.SnapshotsDialog.createChevronDrawable(() -> 0);
        var chevron1 = mindustry.ui.dialogs.SnapshotsDialog.createChevronDrawable(() -> 1);
        var chevron2 = mindustry.ui.dialogs.SnapshotsDialog.createChevronDrawable(() -> 2);
        assertTrue(chevron0.getMinWidth() > 0f && chevron0.getMinHeight() > 0f);
        assertTrue(chevron1.getMinWidth() > 0f && chevron1.getMinHeight() > 0f);
        assertTrue(chevron2.getMinWidth() > 0f && chevron2.getMinHeight() > 0f);

        assertTrue(Core.files.internal("sprites/icon-select-add.png").exists());
        assertTrue(Core.files.internal("sprites/icon-save-rewind.png").exists());

        var stickersIcon = mindustry.ui.dialogs.SnapshotsDialog.getStickersIcon();
        var rewindIcon = mindustry.ui.dialogs.SnapshotsDialog.getRewindIcon();
        assertNotNull(stickersIcon);
        assertNotNull(rewindIcon);
        assertTrue(stickersIcon.getMinWidth() > 0f && stickersIcon.getMinHeight() > 0f);
        assertTrue(rewindIcon.getMinWidth() > 0f && rewindIcon.getMinHeight() > 0f);
        assertTrue(mindustry.ui.dialogs.SnapshotsDialog.customGlyphSize() > 0f);
    }

    @Test
    void testAudioBalancerCascadePersistenceAndUnwrap(){
        String prevJson = mindustry.audio.AudioBalancer.saveToString();
        int prevSfx = Core.settings.getInt("sfxvol", 100);
        boolean prevBalanced = ForkQoL.balancedAudio;
        try{
            mindustry.audio.AudioBalancer.resetAll();
            Core.settings.put("sfxvol", 80);
            ForkQoL.balancedAudio = true;

            var cat = mindustry.audio.AudioBalancer.AudioCategory.weapons;
            String clipKey = "shootTestClip";
            String entityKey = "block:test-turret";
            String partKey = "part:block:test-turret:shoot";

            // Set cascade: Master 80% x Category 70% x Clip 80% x Entity 50% x Part 150%
            mindustry.audio.AudioBalancer.setNode(cat.key, 70, false, false);
            mindustry.audio.AudioBalancer.setNode("clip:" + clipKey, 80, false, false);
            mindustry.audio.AudioBalancer.setNode(entityKey, 50, false, false);
            mindustry.audio.AudioBalancer.setNode(partKey, 150, false, false);

            var info = mindustry.audio.AudioBalancer.computeEffective(cat, clipKey, entityKey, partKey, partKey);
            assertEquals(150, info.ownPct);
            assertFalse(info.ownMuted);
            assertNull(info.higherMutedBy);
            assertEquals(34, info.effectivePct); // 0.8 * 0.7 * 0.8 * 0.5 * 1.5 = 0.336 -> 34%
            assertEquals(0.336f, info.effectiveGain, 0.001f);
            assertEquals(0.42f, info.runtimeGain, 0.001f); // 0.7 * 0.8 * 0.5 * 1.5 = 0.42
            // Preview matches in-game effective volume (including balancedAudio center trim for non-UI SFX)
            assertEquals(0.336f * mindustry.audio.SoundControl.BALANCED_CENTER_TRIM,
                mindustry.audio.AudioBalancer.computePreviewVolume(cat, info.effectiveGain), 0.001f);
            assertEquals(0.336f,
                mindustry.audio.AudioBalancer.computePreviewVolume(mindustry.audio.AudioBalancer.AudioCategory.ui, info.effectiveGain), 0.001f);
            ForkQoL.balancedAudio = false;
            assertEquals(0.336f,
                mindustry.audio.AudioBalancer.computePreviewVolume(cat, info.effectiveGain), 0.001f);
            assertEquals(0f, mindustry.audio.AudioBalancer.computePreviewVolume(cat, 0f), 0.0001f);
            ForkQoL.balancedAudio = true;
            assertTrue(info.higherSummary.contains("Master SFX 80%"));
            assertTrue(info.higherSummary.contains("Weapons & Beams 70%"));
            assertTrue(info.higherSummary.contains("shootTestClip 80%"));
            assertTrue(info.higherSummary.contains("test-turret 50%"));

            // Mute higher layer -> higherMutedBy names highest muted layer
            mindustry.audio.AudioBalancer.setNode(cat.key, 70, true, false);
            var mutedInfo = mindustry.audio.AudioBalancer.computeEffective(cat, clipKey, entityKey, partKey, partKey);
            assertEquals(cat.displayName, mutedInfo.higherMutedBy);
            assertEquals(0f, mutedInfo.runtimeGain, 0.0001f);
            assertEquals(0, mutedInfo.effectivePct);

            // Persistence round-trip
            String json = mindustry.audio.AudioBalancer.saveToString();
            mindustry.audio.AudioBalancer.resetAll();
            assertEquals(0, mindustry.audio.AudioBalancer.modifiedCount());
            mindustry.audio.AudioBalancer.loadFromString(json);
            assertEquals(4, mindustry.audio.AudioBalancer.modifiedCount());
            assertTrue(mindustry.audio.AudioBalancer.getNode(cat.key).muted);
            assertEquals(150, mindustry.audio.AudioBalancer.getNode(partKey).volumePct);

            // Classify clip heuristics
            assertEquals(mindustry.audio.AudioBalancer.AudioCategory.weapons, mindustry.audio.AudioBalancer.classifyClip("sounds/shoot/shootLancer.ogg"));
            assertEquals(mindustry.audio.AudioBalancer.AudioCategory.explosions, mindustry.audio.AudioBalancer.classifyClip("sounds/explosions/explosionReactor.ogg"));
            assertEquals(mindustry.audio.AudioBalancer.AudioCategory.ambient, mindustry.audio.AudioBalancer.classifyClip("sounds/loops/loopConveyor.ogg"));
            assertEquals(mindustry.audio.AudioBalancer.AudioCategory.units, mindustry.audio.AudioBalancer.classifyClip("sounds/movement/mechStep.ogg"));
            assertEquals(mindustry.audio.AudioBalancer.AudioCategory.ui, mindustry.audio.AudioBalancer.classifyClip("sounds/ui/uiButton.ogg"));
            assertEquals(mindustry.audio.AudioBalancer.AudioCategory.blocks, mindustry.audio.AudioBalancer.classifyClip("sounds/block/blockPlace1.ogg"));

            // Unwrap null/none safety
            assertSame(mindustry.gen.Sounds.none, mindustry.audio.AudioBalancer.unwrap(mindustry.gen.Sounds.none));
        }finally{
            ForkQoL.balancedAudio = prevBalanced;
            Core.settings.put("sfxvol", prevSfx);
            mindustry.audio.AudioBalancer.loadFromString(prevJson);
        }
    }

    @Test
    void testMinimapQualityDefaultsAndReset(){
        int prevQuality = ForkQoL.minimapQuality;
        int prevSetting = Core.settings.getInt("qol.minimapquality", ForkQoL.MINIMAP_DETAILED_SPRITES);
        try{
            assertEquals(ForkQoL.MINIMAP_DETAILED_SPRITES, ForkQoL.MINIMAP_DETAILED_SPRITES);
            ForkQoL.minimapQuality = ForkQoL.MINIMAP_DETAILED_SPRITES;
            ForkQoL.resetDefaults();
            assertEquals(ForkQoL.MINIMAP_VANILLA, ForkQoL.minimapQuality);
            assertEquals(ForkQoL.MINIMAP_VANILLA, Core.settings.getInt("qol.minimapquality", -1));
        }finally{
            ForkQoL.minimapQuality = prevQuality;
            Core.settings.put("qol.minimapquality", prevSetting);
        }
    }

    @Test
    void testMinimapSpriteRendererOutlinesSeamsAndCap(){
        int w = 16, h = 16;
        mindustry.world.Tiles tiles = new mindustry.world.Tiles(w, h);
        for(int y = 0; y < h; y++){
            for(int x = 0; x < w; x++){
                mindustry.world.Tile t = new mindustry.world.Tile(x, y, Blocks.stone, Blocks.air, Blocks.air);
                tiles.set(x, y, t);
            }
        }

        // Two touching 1x1 copper walls on Team.sharded at (4,4) and (5,4)
        tiles.getn(4, 4).setBlock(Blocks.copperWall, Team.sharded);
        tiles.getn(5, 4).setBlock(Blocks.copperWall, Team.sharded);

        // Large 2x2 copper wall on Team.sharded at (10,10)..(11,11)
        mindustry.world.Tile bigCenter = tiles.getn(10, 10);
        bigCenter.setBlock(Blocks.copperWallLarge, Team.sharded);
        for(int dy = 0; dy < 2; dy++){
            for(int dx = 0; dx < 2; dx++){
                mindustry.world.Tile other = tiles.getn(10 + dx, 10 + dy);
                if(other != bigCenter){
                    other.setBlock(Blocks.copperWallLarge, Team.sharded);
                    other.build = bigCenter.build;
                }
            }
        }

        int teamRgba = Team.sharded.color.rgba8888();
        arc.graphics.Pixmap pix = new arc.graphics.Pixmap(w * 4, h * 4);
        try{
            // Render in Block Colors (4px) mode
            for(int y = 0; y < h; y++){
                for(int x = 0; x < w; x++){
                    MinimapSpriteRenderer.renderTile4x(pix, tiles, tiles.getn(x, y), ForkQoL.MINIMAP_BLOCK_COLORS, false);
                }
            }

            int py4 = (h - 1 - 4) * 4;
            // Outer West edge of (4,4) has team outline
            assertEquals(teamRgba, pix.get(4 * 4 + 0, py4 + 1));
            // Outer East edge of (5,4) has team outline
            assertEquals(teamRgba, pix.get(5 * 4 + 3, py4 + 1));
            // Shared touching edge between (4,4) and (5,4) is merged (NOT team outline)
            assertNotEquals(teamRgba, pix.get(4 * 4 + 3, py4 + 1));
            assertNotEquals(teamRgba, pix.get(5 * 4 + 0, py4 + 1));
            // Mode 1 interior seam between DIFFERENT same-team buildings: sx==3 of (4,4) is darker than interior sx==2
            int interiorCol = pix.get(4 * 4 + 2, py4 + 1);
            int seamCol = pix.get(4 * 4 + 3, py4 + 1);
            assertNotEquals(interiorCol, seamCol);

            // Inside the SAME 2x2 multiblock, shared edge between (10,10) and (11,10) has NO seam and NO team outline
            int py10 = (h - 1 - 10) * 4;
            assertEquals(pix.get(10 * 4 + 2, py10 + 1), pix.get(10 * 4 + 3, py10 + 1));
            assertNotEquals(teamRgba, pix.get(10 * 4 + 3, py10 + 1));
        }finally{
            pix.dispose();
        }

        // MapIO.generatePreview(Tiles) produces 4px/tile preview
        arc.graphics.Pixmap preview = mindustry.io.MapIO.generatePreview(tiles);
        try{
            assertEquals(w * 4, preview.width);
            assertEquals(h * 4, preview.height);
        }finally{
            preview.dispose();
        }

        // capPixmap downscales >1024px preserving aspect ratio, leaves <=1024px untouched
        arc.graphics.Pixmap big = new arc.graphics.Pixmap(2048, 1024);
        arc.graphics.Pixmap capped = MinimapSpriteRenderer.capPixmap(big, MinimapSpriteRenderer.THUMBNAIL_MAX_DIM);
        try{
            assertEquals(1024, capped.width);
            assertEquals(512, capped.height);
        }finally{
            capped.dispose();
        }

        arc.graphics.Pixmap small = new arc.graphics.Pixmap(256, 128);
        arc.graphics.Pixmap same = MinimapSpriteRenderer.capPixmap(small, MinimapSpriteRenderer.THUMBNAIL_MAX_DIM);
        try{
            assertSame(small, same);
        }finally{
            same.dispose();
        }
    }

    @Test
    void testMultiplayerGuestGameOverSuppressionAndAlert(){
        boolean prev = ForkQoL.gameOverForcedPause;
        try{
            ForkQoL.gameOverForcedPause = true;
            // Guest: suppress on both loss and win (unless editor)
            assertTrue(ForkQoL.shouldSuppressGameOverDialog(true, false, false));
            assertTrue(ForkQoL.shouldSuppressGameOverDialog(true, true, false));
            assertFalse(ForkQoL.shouldSuppressGameOverDialog(true, false, true));
            // Host / SP: suppress on loss, show on win
            assertTrue(ForkQoL.shouldSuppressGameOverDialog(false, false, false));
            assertFalse(ForkQoL.shouldSuppressGameOverDialog(false, true, false));
            assertFalse(ForkQoL.shouldSuppressGameOverDialog(false, false, true));

            // Disabled: never suppress
            ForkQoL.gameOverForcedPause = false;
            assertFalse(ForkQoL.shouldSuppressGameOverDialog(true, false, false));
            assertFalse(ForkQoL.shouldSuppressGameOverDialog(true, true, false));
            assertFalse(ForkQoL.shouldSuppressGameOverDialog(false, false, false));

            // SidebarAlerts guest / PvP / victory variants
            SidebarAlerts alerts = new SidebarAlerts();
            alerts.recordGameOver(null, true, false, null);
            assertEquals(1, alerts.entries.size);
            assertEquals("Game Over", alerts.entries.first().title);
            assertEquals("Waiting for host \u00B7 Esc", alerts.entries.first().detail);
            assertEquals(SidebarAlerts.Severity.critical, alerts.entries.first().severity);

            alerts.recordGameOver(null, true, true, "[#ff0000]Crux[]");
            assertEquals(1, alerts.entries.size);
            assertEquals("Crux Won", alerts.entries.first().title);
            assertEquals("Waiting for host \u00B7 Esc", alerts.entries.first().detail);
            assertEquals(SidebarAlerts.Severity.info, alerts.entries.first().severity);

            alerts.recordGameOver(null, false, true, null);
            assertEquals("Victory", alerts.entries.first().title);
            assertEquals("Paused \u00B7 Rewind / Esc", alerts.entries.first().detail);
        }finally{
            ForkQoL.gameOverForcedPause = prev;
        }
    }

    @Test
    void testPerformanceFragmentWaitValue(){
        float wait = PerformanceFragment.waitValueMs();
        assertTrue(Float.isFinite(wait));
        assertTrue(wait >= 0f);
    }

    @Test
    void testHudMetricsBufferedWidth(){
        float[] state = {-1f, 0f};
        // Initial snaps immediately to desired (max(minWidth, target + pad))
        float w = HudFragment.stepBufferedWidth(0f, 100f, 10f, 92f, 2.5f, 0.016f, state);
        assertEquals(110f, w, 0.01f);

        // Expands immediately when text grows
        w = HudFragment.stepBufferedWidth(w, 130f, 10f, 92f, 2.5f, 0.016f, state);
        assertEquals(140f, w, 0.01f);

        // Does NOT shrink immediately when text narrows (first call arms pending timer at 0)
        w = HudFragment.stepBufferedWidth(w, 95f, 10f, 92f, 2.5f, 1.0f, state);
        assertEquals(140f, w, 0.01f);
        w = HudFragment.stepBufferedWidth(w, 95f, 10f, 92f, 2.5f, 1.5f, state);
        assertEquals(140f, w, 0.01f);

        // Shrinks once hold duration (2.5s elapsed after arming) is reached
        w = HudFragment.stepBufferedWidth(w, 95f, 10f, 92f, 2.5f, 1.1f, state);
        assertEquals(105f, w, 0.01f);

        // Small jitter within pad does not trigger shrink timer
        w = HudFragment.stepBufferedWidth(w, 90f, 10f, 92f, 2.5f, 3.0f, state);
        assertEquals(105f, w, 0.01f);
    }

    @Test
    void testSidebarSchematicTagsPersistenceAndRailFormatting(){
        Seq<String> prev = ForkQoL.getSidebarSchematicTags();
        try{
            ForkQoL.saveSidebarSchematicTags(new Seq<>());
            assertEquals(0, ForkQoL.getSidebarSchematicTags().size);

            assertTrue(ForkQoL.toggleSidebarSchematicTag("Power"));
            assertTrue(ForkQoL.toggleSidebarSchematicTag("Defense"));
            assertTrue(ForkQoL.toggleSidebarSchematicTag("Units"));
            assertTrue(ForkQoL.isSidebarSchematicTag("Power"));
            assertEquals(3, ForkQoL.getSidebarSchematicTags().size);

            // Reorder
            assertTrue(ForkQoL.moveSidebarSchematicTag("Units", -1));
            assertEquals("Units", ForkQoL.getSidebarSchematicTags().get(1));
            assertFalse(ForkQoL.moveSidebarSchematicTag("Power", -1));

            // Rename
            ForkQoL.renameSidebarSchematicTag("Units", "Factory");
            assertFalse(ForkQoL.isSidebarSchematicTag("Units"));
            assertTrue(ForkQoL.isSidebarSchematicTag("Factory"));

            // Remove
            ForkQoL.removeSidebarSchematicTag("Defense");
            assertFalse(ForkQoL.isSidebarSchematicTag("Defense"));
            assertEquals(2, ForkQoL.getSidebarSchematicTags().size);

            // Deduplication on save
            ForkQoL.saveSidebarSchematicTags(Seq.with("Power", "Power", "Factory"));
            assertEquals(2, ForkQoL.getSidebarSchematicTags().size);

            // Rail label formatting across languages & icon glyphs
            assertEquals("\uE800", ForkQoL.formatRailTagText("\uE800Power", 26f, s -> s.length() * 10f));
            assertEquals("Po", ForkQoL.formatRailTagText("[accent]Power[]", 26f, s -> s.length() * 10f));
            // Wide CJK glyphs: 2 chars exceed 26px (2 * 18 = 36 > 26) -> cleanly falls back to 1 char
            assertEquals("\u7535", ForkQoL.formatRailTagText("\u7535\u529B", 26f, s -> s.length() * 18f));
            assertEquals("?", ForkQoL.formatRailTagText("   ", 26f, s -> 0f));
        }finally{
            ForkQoL.saveSidebarSchematicTags(prev);
        }
    }

    @Test
    void testPlayerPingWatcherEntryAndLocation(){
        assertEquals("Watcher", LeftSidebarFragment.TabId.alerts.title);
        assertEquals("Stickers", LeftSidebarFragment.TabId.stickers.title);
        assertEquals("Rewind", LeftSidebarFragment.TabId.snapshots.title);

        SidebarAlerts alerts = new SidebarAlerts();
        alerts.recordPlayerPing("Alice", 160f, 240f, "Defend here!", arc.graphics.Color.cyan);
        assertEquals(1, alerts.entries.size);
        SidebarAlerts.AlertEntry e1 = alerts.entries.first();
        assertEquals(SidebarAlerts.AlertKind.playerPing, e1.kind);
        assertEquals(SidebarAlerts.Severity.info, e1.severity);
        assertTrue(e1.hasLocation);
        assertEquals(160f, e1.worldX, 0.01f);
        assertEquals(240f, e1.worldY, 0.01f);
        assertEquals("Alice[]", e1.title);
        assertEquals("Defend here!", e1.detail);
        assertNotNull(e1.iconTint);
        assertEquals(arc.graphics.Color.cyan, e1.iconTint);
        assertEquals(0L, e1.flashMillis);
        assertSame(LeftSidebarFragment.PING_DIAMOND_ICON, LeftSidebarFragment.resolveAlertFallbackIcon(e1));
        assertEquals(42f, LeftSidebarFragment.JUMP_BOTTOM_MIN_SIZE, 0.01f);

        // Same player pinging a different location & text replaces their previous ping (1 per player, matching vanilla) and triggers flash
        alerts.recordPlayerPing("Alice", 400f, 480f, "Attack north!", arc.graphics.Color.cyan);
        assertEquals(1, alerts.entries.size);
        assertEquals(400f, alerts.entries.first().worldX, 0.01f);
        assertEquals(480f, alerts.entries.first().worldY, 0.01f);
        assertEquals("Attack north!", alerts.entries.first().detail);
        assertTrue(alerts.entries.first().flashMillis > 0L);
        assertTrue(alerts.entries.first().flashProgress(alerts.entries.first().flashMillis + 100L) > 0f);
        assertEquals(-1f, alerts.entries.first().flashProgress(alerts.entries.first().flashMillis + 1000L), 0.001f);

        // Different player with no text -> shows tile coordinates
        alerts.recordPlayerPing("Bob", 80f, 120f, null);
        assertEquals(2, alerts.entries.size);
        assertEquals("(10, 15)", alerts.entries.get(1).detail);

        // Collapsed watcher cards: clickable only when entry has a world location
        assertEquals(arc.scene.event.Touchable.enabled, LeftSidebarFragment.collapsedAlertTouchable(true));
        assertEquals(arc.scene.event.Touchable.disabled, LeftSidebarFragment.collapsedAlertTouchable(false));
    }

    @Test
    void testMinimapUnitRenderingAndToggle(){
        boolean prevShow = ForkQoL.minimapShowUnits;
        boolean prevFog = Vars.state.rules.fog;
        try{
            ForkQoL.setMinimapShowUnits(true);
            assertTrue(ForkQoL.minimapShowUnits);
            ForkQoL.setMinimapShowUnits(false);
            assertFalse(ForkQoL.minimapShowUnits);
            ForkQoL.syncFromSettings();
            assertFalse(ForkQoL.minimapShowUnits);
            ForkQoL.resetDefaults();
            assertTrue(ForkQoL.minimapShowUnits);

            // Outline offset: 2f (1px at 4px/tile) when zoomed in, >= 1.15 * scaleFactor when zoomed out
            assertEquals(2f, MinimapRenderer.computeUnitOutlineOffset(0.5f), 0.001f);
            assertEquals(2f, MinimapRenderer.computeUnitOutlineOffset(1.0f), 0.001f);
            assertEquals(4.6f, MinimapRenderer.computeUnitOutlineOffset(4.0f), 0.001f);

            // Region resolver prefers fullIcon when found and falls back otherwise
            arc.graphics.g2d.TextureRegion fallback = new arc.graphics.g2d.TextureRegion();
            assertSame(fallback, MinimapRenderer.resolveMinimapUnitRegion(null, fallback));
            arc.graphics.g2d.TextureRegion foundFull = new arc.graphics.g2d.TextureRegion(){
                @Override
                public boolean found(){
                    return true;
                }
            };
            arc.graphics.g2d.TextureRegion missingFull = new arc.graphics.g2d.TextureRegion(){
                @Override
                public boolean found(){
                    return false;
                }
            };
            mindustry.type.UnitType testUnitType = UnitTypes.eclipse;
            arc.graphics.g2d.TextureRegion prevFull = testUnitType.fullIcon;
            try{
                testUnitType.fullIcon = foundFull;
                assertSame(foundFull, MinimapRenderer.resolveMinimapUnitRegion(testUnitType, fallback));
                testUnitType.fullIcon = missingFull;
                assertSame(fallback, MinimapRenderer.resolveMinimapUnitRegion(testUnitType, fallback));
            }finally{
                testUnitType.fullIcon = prevFull;
            }

            // Draw order: ground < flying, non-boss < boss, smaller < larger
            mindustry.gen.Unit dagger = UnitTypes.dagger.create(Team.crux);
            mindustry.gen.Unit reign = UnitTypes.reign.create(Team.crux);
            mindustry.gen.Unit flare = UnitTypes.flare.create(Team.sharded);
            mindustry.gen.Unit eclipse = UnitTypes.eclipse.create(Team.sharded);

            assertTrue(MinimapSpriteRenderer.UNIT_DRAW_ORDER.compare(dagger, reign) < 0);
            assertTrue(MinimapSpriteRenderer.UNIT_DRAW_ORDER.compare(dagger, flare) < 0);
            assertTrue(MinimapSpriteRenderer.UNIT_DRAW_ORDER.compare(reign, flare) < 0);
            assertTrue(MinimapSpriteRenderer.UNIT_DRAW_ORDER.compare(flare, eclipse) < 0);

            eclipse.apply(StatusEffects.boss, 60f);
            mindustry.gen.Unit bigFlare = UnitTypes.flare.create(Team.sharded);
            assertTrue(MinimapSpriteRenderer.UNIT_DRAW_ORDER.compare(bigFlare, eclipse) < 0);

            // CPU thumbnail unit rendering on 16x16 world (64x64 pixmap)
            Vars.state.rules.fog = false;
            arc.graphics.Pixmap out = new arc.graphics.Pixmap(64, 64);
            try{
                dagger.set(8f * Vars.tilesize, 8f * Vars.tilesize);
                MinimapSpriteRenderer.renderUnits4x(out, 16, 16, Seq.with(dagger), Team.sharded);
                int cx = (int)((dagger.x / Vars.tilesize + 0.5f) * MinimapSpriteRenderer.PX_PER_TILE);
                int cy = (int)((16f - (dagger.y / Vars.tilesize + 0.5f)) * MinimapSpriteRenderer.PX_PER_TILE);
                int cruxRgba = Team.crux.color.rgba8888() | 0xff;
                boolean foundCruxOutline = false;
                for(int dy = -6; dy <= 6; dy++){
                    for(int dx = -6; dx <= 6; dx++){
                        if(out.get(cx + dx, cy + dy) == cruxRgba){
                            foundCruxOutline = true;
                            break;
                        }
                    }
                    if(foundCruxOutline) break;
                }
                assertTrue(foundCruxOutline);

                // Flying Sharded unit at the same position draws on top of ground Crux unit
                flare.set(8f * Vars.tilesize, 8f * Vars.tilesize);
                MinimapSpriteRenderer.renderUnits4x(out, 16, 16, Seq.with(flare, dagger), Team.sharded);
                int shardedRgba = Team.sharded.color.rgba8888() | 0xff;
                boolean foundShardedOutline = false;
                for(int dy = -6; dy <= 6; dy++){
                    for(int dx = -6; dx <= 6; dx++){
                        if(out.get(cx + dx, cy + dy) == shardedRgba){
                            foundShardedOutline = true;
                            break;
                        }
                    }
                    if(foundShardedOutline) break;
                }
                assertTrue(foundShardedOutline);
            }finally{
                out.dispose();
            }

            // Fog skipping: hidden enemy unit produces no pixels
            Vars.state.rules.fog = true;
            arc.graphics.Pixmap fogOut = new arc.graphics.Pixmap(64, 64);
            try{
                dagger.set(8f * Vars.tilesize, 8f * Vars.tilesize);
                MinimapSpriteRenderer.renderUnits4x(fogOut, 16, 16, Seq.with(dagger), Team.sharded);
                int nonEmpty = 0;
                for(int y = 0; y < 64; y++){
                    for(int x = 0; x < 64; x++){
                        if((fogOut.get(x, y) & 0xff) != 0) nonEmpty++;
                    }
                }
                // Only skip if headless fog reports unit in fog
                if(dagger.inFogTo(Team.sharded)){
                    assertEquals(0, nonEmpty);
                }
            }finally{
                fogOut.dispose();
            }
        }finally{
            ForkQoL.setMinimapShowUnits(prevShow);
            Vars.state.rules.fog = prevFog;
        }
    }

    @Test
    void testMinimapBlockStampTeamRecoloringAll256Teams(){
        arc.graphics.Pixmap sprite = new arc.graphics.Pixmap(8, 8);
        arc.graphics.Pixmap teamMask = new arc.graphics.Pixmap(8, 8);
        try{
            int steel = 0x555a66ff;
            int bakedYellow = 0xffd37fff;
            for(int y = 0; y < 8; y++){
                for(int x = 0; x < 8; x++){
                    if(x < 4){
                        sprite.set(x, y, steel);
                        teamMask.set(x, y, 0);
                    }else{
                        sprite.set(x, y, bakedYellow);
                        int shade = y < 2 ? 0xffffffff : (y < 4 ? 0xdcc6c6ff : 0x9d7f7fff);
                        teamMask.set(x, y, shade);
                    }
                }
            }

            MinimapSpriteRenderer.BlockStamp stamp = MinimapSpriteRenderer.bakeBlockStamp(
                new arc.graphics.g2d.PixmapRegion(sprite),
                new arc.graphics.g2d.PixmapRegion(teamMask),
                4
            );
            assertNotNull(stamp.teamW0);

            // Verify all 256 teams (palette teams, non-palette base teams, and custom high-ID teams)
            for(Team team : Team.all){
                assertEquals(steel, MinimapSpriteRenderer.sampleStamp(stamp, 0, 0, false, 0, team));
                assertEquals(team.palettei[0], MinimapSpriteRenderer.sampleStamp(stamp, 2, 0, false, 0, team));
                assertEquals(team.palettei[1], MinimapSpriteRenderer.sampleStamp(stamp, 2, 1, false, 0, team));
                assertEquals(team.palettei[2], MinimapSpriteRenderer.sampleStamp(stamp, 2, 2, false, 0, team));
            }
        }finally{
            sprite.dispose();
            teamMask.dispose();
        }
    }

    @Test
    void testMinimapOutlinePassCountAndThrottledSettingsSync(){
        assertEquals(4, MinimapRenderer.unitOutlinePassCount());

        boolean prevShow = ForkQoL.minimapShowUnits;
        try{
            Core.settings.put("qol.minimapshowunits", true);
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.minimapShowUnits);

            // Change backing setting directly; throttled sync < 0.25s must skip reading settings
            Core.settings.put("qol.minimapshowunits", false);
            ForkQoL.syncFromSettingsThrottled(0.10f);
            assertTrue(ForkQoL.minimapShowUnits);

            // Once elapsed >= 0.25s, throttled sync reads the new value
            ForkQoL.syncFromSettingsThrottled(0.20f);
            assertFalse(ForkQoL.minimapShowUnits);
        }finally{
            ForkQoL.setMinimapShowUnits(prevShow);
        }
    }

    @Test
    void testAudioBalancerCachedGainConsistency(){
        String prev = mindustry.audio.AudioBalancer.saveToString();
        try{
            mindustry.audio.AudioBalancer.install();
            mindustry.audio.AudioBalancer.updateFrameTime();
            mindustry.audio.AudioBalancer.resetAll();

            // Pick a real block with an ambient sound (e.g. coalCentrifuge / smelter)
            mindustry.audio.AudioBalancer.EntityEntry ambBlockEntry = mindustry.audio.AudioBalancer.blocks.find(e ->
                e.parts.contains(p -> p.isAmbient));
            if(ambBlockEntry != null){
                mindustry.audio.AudioBalancer.PartEntry ambPart = ambBlockEntry.parts.find(p -> p.isAmbient);
                mindustry.world.Block blk = Vars.content.block(ambBlockEntry.name);
                assertNotNull(blk);
                assertEquals(1f, mindustry.audio.AudioBalancer.getAmbientGain(blk), 0.001f);

                mindustry.audio.AudioBalancer.setNode(ambPart.partKey, 40, false, false);
                assertEquals(0.4f, mindustry.audio.AudioBalancer.getAmbientGain(blk), 0.001f);

                mindustry.audio.AudioBalancer.setNode(ambPart.category.key, 50, false, false);
                assertEquals(0.2f, mindustry.audio.AudioBalancer.getAmbientGain(blk), 0.001f);

                mindustry.audio.AudioBalancer.resetEntity(ambBlockEntry);
                assertEquals(0.5f, mindustry.audio.AudioBalancer.getAmbientGain(blk), 0.001f);

                mindustry.audio.AudioBalancer.resetAll();
                assertEquals(1f, mindustry.audio.AudioBalancer.getAmbientGain(blk), 0.001f);
            }

            // Verify raw sound clip cached gain updates via setNode / loadFromString / resetNode
            if(!mindustry.audio.AudioBalancer.clips.isEmpty()){
                mindustry.audio.AudioBalancer.SoundClipEntry clip = mindustry.audio.AudioBalancer.clips.first();
                mindustry.audio.AudioBalancer.setNode(clip.nodeKey(), 25, false, false);
                assertEquals(0.25f, mindustry.audio.AudioBalancer.getRawSoundGain(clip.rawSound), 0.001f);

                String saved = mindustry.audio.AudioBalancer.saveToString();
                mindustry.audio.AudioBalancer.resetNode(clip.nodeKey());
                assertEquals(1f, mindustry.audio.AudioBalancer.getRawSoundGain(clip.rawSound), 0.001f);

                mindustry.audio.AudioBalancer.loadFromString(saved);
                assertEquals(0.25f, mindustry.audio.AudioBalancer.getRawSoundGain(clip.rawSound), 0.001f);
            }
        }finally{
            mindustry.audio.AudioBalancer.loadFromString(prev);
        }
    }

    @Test
    void testShowHiddenContentDatabaseAndSandboxPlacement(){
        boolean prevShow = ForkQoL.showHiddenContent;
        boolean prevInfinite = Vars.state.rules.infiniteResources;
        boolean prevEditor = Vars.state.rules.editor;
        GameState.State prevState = Vars.state.getState();

        try{
            // 1. Persistence via ForkQoL
            ForkQoL.setShowHiddenContent(true);
            assertTrue(ForkQoL.showHiddenContent);
            ForkQoL.showHiddenContent = false;
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.showHiddenContent);

            ForkQoL.setShowHiddenContent(false);
            assertFalse(ForkQoL.showHiddenContent);
            assertFalse(Core.settings.getBool("qol.showhiddencontent", true));

            // 2. Database filtering and Environment tag grouping
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Items.fissileMatter, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Liquids.gallium, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(UnitTypes.latum, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.slagCentrifuge, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.shieldProjector, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.worldProcessor, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.stone, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.oreCopper, Planets.sun, "", false));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.boulder, Planets.sun, "", false));

            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Items.fissileMatter, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Liquids.gallium, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(UnitTypes.latum, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.slagCentrifuge, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.shieldProjector, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.worldProcessor, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.stone, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.oreCopper, Planets.sun, "", true));
            assertTrue(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Blocks.boulder, Planets.sun, "", true));

            assertEquals("environment", mindustry.ui.dialogs.DatabaseDialog.resolveDatabaseTag(Blocks.stone));
            assertEquals("environment", mindustry.ui.dialogs.DatabaseDialog.resolveDatabaseTag(Blocks.oreCopper));
            assertEquals("environment", mindustry.ui.dialogs.DatabaseDialog.resolveDatabaseTag(Blocks.boulder));
            assertEquals("crafting", mindustry.ui.dialogs.DatabaseDialog.resolveDatabaseTag(Blocks.slagCentrifuge));
            assertEquals("effect", mindustry.ui.dialogs.DatabaseDialog.resolveDatabaseTag(Blocks.shieldProjector));
            assertEquals("logic", mindustry.ui.dialogs.DatabaseDialog.resolveDatabaseTag(Blocks.worldProcessor));

            // Planets and ConstructBlocks remain excluded even with showHidden=true
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(Planets.serpulo, Planets.sun, "", true));
            assertFalse(mindustry.ui.dialogs.DatabaseDialog.shouldIncludeInDatabase(mindustry.world.blocks.ConstructBlock.get(1), Planets.sun, "", true));

            // 3. Sandbox/Editor hidden buildable block visibility
            Vars.state.set(GameState.State.playing);
            Vars.state.rules.infiniteResources = true;
            Vars.state.rules.editor = false;

            ForkQoL.setShowHiddenContent(false);
            assertFalse(ForkQoL.allowHiddenSandboxBlocks());
            assertFalse(ForkQoL.isHiddenSandboxBlock(Blocks.slagCentrifuge));
            assertFalse(Blocks.slagCentrifuge.isVisible());

            ForkQoL.setShowHiddenContent(true);
            assertTrue(ForkQoL.allowHiddenSandboxBlocks());
            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.slagCentrifuge));
            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.shieldProjector));
            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.worldProcessor));
            assertTrue(Blocks.slagCentrifuge.isVisible());
            assertTrue(Blocks.slagCentrifuge.isPlaceable());
            assertTrue(Blocks.shieldProjector.isVisible());
            assertTrue(Blocks.shieldProjector.isPlaceable());
            assertTrue(Blocks.worldProcessor.isVisible());
            assertTrue(Blocks.worldProcessor.isPlaceable());

            // Environment blocks are routed to the dedicated Environment tab (not Distribution)
            assertTrue(ForkQoL.isEnvironmentBlock(Blocks.stone));
            assertTrue(ForkQoL.isEnvironmentBlock(Blocks.oreCopper));
            assertTrue(ForkQoL.isEnvironmentBlock(Blocks.boulder));
            assertTrue(ForkQoL.isEnvironmentBlock(Blocks.removeWall));
            assertTrue(ForkQoL.isEnvironmentBlock(Blocks.removeOre));
            assertTrue(ForkQoL.isEnvironmentBlock(Blocks.cliff));
            assertFalse(ForkQoL.isEnvironmentBlock(Blocks.conveyor));
            assertFalse(ForkQoL.isEnvironmentBlock(Blocks.slagCentrifuge));
            assertFalse(ForkQoL.isEnvironmentBlock(Blocks.worldProcessor));

            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.stone));
            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.oreCopper));
            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.boulder));
            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.removeWall));
            assertTrue(ForkQoL.isHiddenSandboxBlock(Blocks.removeOre));
            assertTrue(Blocks.stone.isVisible());
            assertTrue(Blocks.stone.isPlaceable());
            assertTrue(Blocks.removeWall.isVisible());
            assertTrue(Blocks.removeOre.isVisible());

            // Non-placeable internal environment blocks are never injected by showHiddenContent
            assertFalse(ForkQoL.isHiddenSandboxBlock(Blocks.air));
            assertFalse(ForkQoL.isHiddenSandboxBlock(Blocks.spawn));
            assertFalse(ForkQoL.isHiddenSandboxBlock(Blocks.cliff));

            // Non-sandbox, non-editor game keeps hidden blocks blocked
            Vars.state.rules.infiniteResources = false;
            Vars.state.rules.editor = false;
            assertFalse(ForkQoL.allowHiddenSandboxBlocks());
            assertFalse(ForkQoL.isHiddenSandboxBlock(Blocks.slagCentrifuge));
            assertFalse(Blocks.slagCentrifuge.isVisible());
        }finally{
            ForkQoL.setShowHiddenContent(prevShow);
            Vars.state.rules.infiniteResources = prevInfinite;
            Vars.state.rules.editor = prevEditor;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testEnvironmentBuildTabAndRevealNoConflict(){
        boolean prevShow = ForkQoL.showHiddenContent;
        boolean prevInfinite = Vars.state.rules.infiniteResources;
        boolean prevEditor = Vars.state.rules.editor;
        GameState.State prevState = Vars.state.getState();
        Seq<mindustry.world.Block> prevRevealed = Vars.state.rules.revealedBlocks.toSeq();

        try{
            PlacementFragment frag = new PlacementFragment();
            Vars.state.set(GameState.State.playing);
            Vars.state.rules.revealedBlocks.clear();

            // 1. Sandbox with showHiddenContent ON: environment blocks in Environment tab, sorted, NOT in Distribution
            Vars.state.rules.infiniteResources = true;
            Vars.state.rules.editor = false;
            ForkQoL.setShowHiddenContent(true);

            Seq<mindustry.world.Block> envBlocks = frag.getEnvironmentBlocks();
            assertTrue(envBlocks.contains(Blocks.removeWall));
            assertTrue(envBlocks.contains(Blocks.removeOre));
            assertTrue(envBlocks.contains(Blocks.oreCopper));
            assertTrue(envBlocks.contains(Blocks.stone));
            assertTrue(envBlocks.contains(Blocks.boulder));
            assertFalse(envBlocks.contains(Blocks.air));
            assertFalse(envBlocks.contains(Blocks.spawn));
            assertFalse(envBlocks.contains(Blocks.cliff));

            // Verify deterministic order: remove tools < ores < floors < walls < props
            int idxRemove = envBlocks.indexOf(Blocks.removeWall);
            int idxOre = envBlocks.indexOf(Blocks.oreCopper);
            int idxFloor = envBlocks.indexOf(Blocks.stone);
            int idxProp = envBlocks.indexOf(Blocks.boulder);
            assertTrue(idxRemove < idxOre);
            assertTrue(idxOre < idxFloor);
            assertTrue(idxFloor < idxProp);

            Seq<mindustry.world.Block> distBlocks = frag.getUnlockedByCategory(Category.distribution);
            assertFalse(distBlocks.contains(Blocks.stone));
            assertFalse(distBlocks.contains(Blocks.oreCopper));
            assertFalse(distBlocks.contains(Blocks.removeWall));
            assertFalse(distBlocks.contains(Blocks.boulder));

            // 2. Overlap check: map reveals oreCopper & cliff while showHiddenContent is ON in Sandbox
            Vars.state.rules.revealedBlocks.add(Blocks.oreCopper);
            Vars.state.rules.revealedBlocks.add(Blocks.cliff);
            Seq<mindustry.world.Block> overlapEnv = frag.getEnvironmentBlocks();
            assertEquals(1, overlapEnv.count(b -> b == Blocks.oreCopper));
            assertTrue(overlapEnv.contains(Blocks.cliff));
            assertFalse(frag.getUnlockedByCategory(Category.distribution).contains(Blocks.oreCopper));
            assertFalse(frag.getUnlockedByCategory(Category.distribution).contains(Blocks.cliff));

            // 3. Toggling showHiddenContent OFF keeps map-revealed blocks in Environment tab
            ForkQoL.setShowHiddenContent(false);
            Seq<mindustry.world.Block> revealedOnly = frag.getEnvironmentBlocks();
            assertTrue(revealedOnly.contains(Blocks.oreCopper));
            assertTrue(revealedOnly.contains(Blocks.cliff));
            assertFalse(revealedOnly.contains(Blocks.stone));
            assertFalse(frag.getUnlockedByCategory(Category.distribution).contains(Blocks.oreCopper));

            // 4. Non-sandbox with showHiddenContent ON + map reveal: ONLY map-revealed block appears
            Vars.state.rules.infiniteResources = false;
            Vars.state.rules.editor = false;
            Vars.state.rules.revealedBlocks.clear();
            Vars.state.rules.revealedBlocks.add(Blocks.oreCopper);
            ForkQoL.setShowHiddenContent(true);
            Seq<mindustry.world.Block> survivalEnv = frag.getEnvironmentBlocks();
            assertEquals(1, survivalEnv.size);
            assertEquals(Blocks.oreCopper, survivalEnv.first());
            assertFalse(frag.getUnlockedByCategory(Category.distribution).contains(Blocks.oreCopper));
        }finally{
            Vars.state.rules.revealedBlocks.clear();
            Vars.state.rules.revealedBlocks.addAll(prevRevealed);
            ForkQoL.setShowHiddenContent(prevShow);
            Vars.state.rules.infiniteResources = prevInfinite;
            Vars.state.rules.editor = prevEditor;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testWatcherPingIconExpiryDedupAndSchematicScroll(){
        // 1. PING_DIAMOND_ICON has non-zero min dimensions so Scaling.fit renders it
        assertTrue(LeftSidebarFragment.PING_DIAMOND_ICON.getMinWidth() > 0f);
        assertTrue(LeftSidebarFragment.PING_DIAMOND_ICON.getMinHeight() > 0f);

        // 2. Stale ping auto-expires at 60s regardless of alertHistoryMin
        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.getBuiltIn(SidebarAlerts.AlertKind.blocksDestroyed).triggerValue = 0f;
        long baseMs = 1_000_000L;
        alerts.recordPlayerPing("Alice", 100f, 100f, "Look here");
        alerts.entries.get(0).triggeredMillis = baseMs;
        alerts.entries.get(0).updatedMillis = baseMs;
        alerts.recordBlockDestroyed(Blocks.duo, 200f, 200f);
        alerts.entries.get(1).triggeredMillis = baseMs;
        alerts.entries.get(1).updatedMillis = baseMs;

        alerts.pruneStalePings(baseMs + SidebarAlerts.PING_EXPIRE_MS - 1L);
        assertEquals(2, alerts.activeCount());

        alerts.pruneStalePings(baseMs + SidebarAlerts.PING_EXPIRE_MS);
        assertEquals(1, alerts.activeCount());
        assertEquals(SidebarAlerts.AlertKind.blocksDestroyed, alerts.entries.get(0).kind);

        // 3. Effect dedup emergency badge is persistent, updates pressure, and auto-clears
        alerts.updateEffectDedupState(true, 112);
        SidebarAlerts.AlertEntry dedup = alerts.entries.find(e -> e.kind == SidebarAlerts.AlertKind.effectDedupEmergency);
        assertNotNull(dedup);
        assertTrue(dedup.persistentState);
        assertEquals(SidebarAlerts.Severity.warning, dedup.severity);
        assertEquals("Effect Dedup", dedup.title);
        assertEquals("Emergency \u00B7 112%", dedup.detail);
        assertEquals(mindustry.gen.Icon.warning, LeftSidebarFragment.resolveAlertFallbackIcon(dedup));

        alerts.updateEffectDedupState(true, 128);
        assertEquals("Emergency \u00B7 128%", dedup.detail);

        alerts.updateEffectDedupState(false, 40);
        assertNull(alerts.entries.find(e -> e.kind == SidebarAlerts.AlertKind.effectDedupEmergency));

        // 4. Per-tag schematic scroll positions are stored independently
        LeftSidebarFragment sidebar = new LeftSidebarFragment();
        assertEquals(0f, sidebar.getSavedSchematicTagScroll("Unseen"), 0.001f);
        sidebar.setSavedSchematicTagScroll("Power", 240f);
        sidebar.setSavedSchematicTagScroll("Defense", 95f);
        assertEquals(240f, sidebar.getSavedSchematicTagScroll("Power"), 0.001f);
        assertEquals(95f, sidebar.getSavedSchematicTagScroll("Defense"), 0.001f);
        assertEquals(0f, sidebar.getSavedSchematicTagScroll("Other"), 0.001f);
    }

    @Test
    void testCoreItemsShowZeroAndSidebarToolKeybinds(){
        boolean prevShowZero = ForkQoL.coreItemShowZero;
        try{
            // 1. ForkQoL.coreItemShowZero persistence
            ForkQoL.coreItemShowZero = false;
            Core.settings.put("qol.coreitemshowzero", true);
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.coreItemShowZero);

            // 2. CoreItemsDisplay.shouldShowItem planet & zero-count rules
            ObjectSet<mindustry.type.Item> hidden = new ObjectSet<>();
            hidden.add(Items.surgeAlloy);

            // Serpulo: unlocked Serpulo items show at 0; Erekir-only, hidden, locked, or hiddenBuildItems excluded
            assertTrue(CoreItemsDisplay.shouldShowItem(Items.copper, true, Planets.serpulo, hidden, true, 0, false));
            assertTrue(CoreItemsDisplay.shouldShowItem(Items.titanium, true, Planets.serpulo, hidden, true, 0, false));
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.beryllium, true, Planets.serpulo, hidden, true, 0, false));
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.tungsten, true, Planets.serpulo, hidden, true, 0, false));
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.fissileMatter, true, Planets.serpulo, hidden, true, 0, false));
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.titanium, true, Planets.serpulo, hidden, false, 0, false));
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.surgeAlloy, true, Planets.serpulo, hidden, true, 0, false));

            // Erekir: unlocked Erekir items show at 0; Serpulo-only excluded
            assertTrue(CoreItemsDisplay.shouldShowItem(Items.beryllium, true, Planets.erekir, hidden, true, 0, false));
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.copper, true, Planets.erekir, hidden, true, 0, false));

            // Both planets active (Planets.sun): both Serpulo and Erekir unlocked items show at 0
            assertTrue(CoreItemsDisplay.shouldShowItem(Items.copper, true, Planets.sun, hidden, true, 0, false));
            assertTrue(CoreItemsDisplay.shouldShowItem(Items.beryllium, true, Planets.sun, hidden, true, 0, false));
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.fissileMatter, true, Planets.sun, hidden, true, 0, false));

            // Setting OFF: only stocked or previously used items appear
            assertFalse(CoreItemsDisplay.shouldShowItem(Items.copper, false, Planets.serpulo, null, true, 0, false));
            assertTrue(CoreItemsDisplay.shouldShowItem(Items.copper, false, Planets.serpulo, null, true, 5, false));
            assertTrue(CoreItemsDisplay.shouldShowItem(Items.copper, false, Planets.serpulo, null, true, 0, true));

            // 3. Sidebar tool keybinds under fork_qol defaulted to num1..num9, num0
            assertEquals(10, LeftSidebarFragment.SIDEBAR_TOOL_BINDS.length);
            arc.input.KeyCode[] expected = {
                arc.input.KeyCode.num1, arc.input.KeyCode.num2, arc.input.KeyCode.num3,
                arc.input.KeyCode.num4, arc.input.KeyCode.num5, arc.input.KeyCode.num6,
                arc.input.KeyCode.num7, arc.input.KeyCode.num8, arc.input.KeyCode.num9,
                arc.input.KeyCode.num0
            };
            assertEquals("fork_qol", mindustry.input.Binding.lockInfo.category);
            for(int i = 0; i < 10; i++){
                assertEquals(expected[i], LeftSidebarFragment.SIDEBAR_TOOL_BINDS[i].defaultValue);
            }
        }finally{
            ForkQoL.coreItemShowZero = prevShowZero;
            Core.settings.put("qol.coreitemshowzero", prevShowZero);
        }
    }

    @Test
    void testChatTranslatorParsingScriptSkipGlossaryAndApiHelpers(){
        boolean prevAuto = ForkQoL.chatAutoTranslate;
        String prevTarget = ForkQoL.chatTranslateTarget;
        String prevEmail = ForkQoL.chatTranslateEmail;
        boolean prevGlossary = ForkQoL.chatTranslateGlossary;
        Seq<String> prevSkip = ForkQoL.getChatTranslateSkipLangs();
        try{
            ChatTranslator.resetProtectionStateForTests();
            ChatTranslator.clearOwnMessages();
            ChatTranslator.GameGlossary.clear();

            // 1. Incoming message parsing & formatting stripping
            ChatTranslator.ParsedMessage p1 = ChatTranslator.parseIncomingMessage("[coral][[PlayerOne][coral]]:[white] \uE800hello world");
            assertTrue(p1.isPlayerMessage);
            assertEquals("PlayerOne", p1.sender);
            assertEquals("hello world", p1.body);

            ChatTranslator.ParsedMessage p2 = ChatTranslator.parseIncomingMessage("<Alice>: necesito crio");
            assertTrue(p2.isPlayerMessage);
            assertEquals("Alice", p2.sender);
            assertEquals("necesito crio", p2.body);

            ChatTranslator.ParsedMessage sys = ChatTranslator.parseIncomingMessage("[accent]Server restarting in 5 minutes.");
            assertFalse(sys.isPlayerMessage);
            assertEquals("Server restarting in 5 minutes.", sys.body);

            // Own message tracking
            ChatTranslator.recordOwnSentMessage("my own test message");
            ChatTranslator.ParsedMessage own = ChatTranslator.parseIncomingMessage("[coral][[SomeoneElse][coral]]:[white] my own test message");
            assertTrue(ChatTranslator.isOwnMessage(own));

            // 2. Unicode script detection
            assertEquals("zh-CN", ChatTranslator.detectScriptLanguage("需要更多的钍反应堆"));
            assertEquals("ja", ChatTranslator.detectScriptLanguage("こんにちは世界"));
            assertEquals("ko", ChatTranslator.detectScriptLanguage("안녕하세요"));
            assertEquals("ru", ChatTranslator.detectScriptLanguage("нужен криофлюид"));
            assertEquals("ar", ChatTranslator.detectScriptLanguage("مرحبا بالعالم"));
            assertEquals("th", ChatTranslator.detectScriptLanguage("สวัสดีครับ"));
            assertEquals("el", ChatTranslator.detectScriptLanguage("γεια σου"));
            assertEquals("hi", ChatTranslator.detectScriptLanguage("नमस्ते दुनिया"));
            assertNull(ChatTranslator.detectScriptLanguage("need more cryofluid"));

            // 3. Auto-translate filtering & multilingual skip languages
            ForkQoL.chatAutoTranslate = false;
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: 需要冷冻液", "en"));

            ForkQoL.chatAutoTranslate = true;
            ForkQoL.saveChatTranslateSkipLangs(Seq.with("en", "zh-CN"));
            assertFalse(ChatTranslator.shouldAutoTranslate("[accent]Server broadcast", "en"));
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: /help", "en"));
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: gg", "en"));
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: 12345", "en"));
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: need more cryo", "en"));
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: 需要冷冻液", "en"));
            assertTrue(ChatTranslator.shouldAutoTranslate("[Alice]: нужен криофлюид", "en"));

            // 4. Built-in Game Term Glossary (bundle.properties + bundle_zh_CN.properties + bundle_ru.properties)
            ForkQoL.chatTranslateGlossary = true;
            ChatTranslator.GlossaryMaskResult zhMask = ChatTranslator.GameGlossary.applyMask("需要更多的钍反应堆和冷冻液", "zh-CN", "en");
            assertEquals(2, zhMask.replacements.size);
            assertFalse(zhMask.fullyCovered);
            String zhRestored = ChatTranslator.GameGlossary.restoreTerms(zhMask.maskedText, zhMask.replacements, true);
            assertNotNull(zhRestored);
            assertTrue(zhRestored.contains("[#e8d19c]Thorium Reactor[white]"));
            assertTrue(zhRestored.contains("[#e8d19c]Cryofluid[white]"));

            // In-place formatted translation keeps colored sender prefix + plain white text + source language tag
            ChatTranslator.TranslationRecord inlineRec = new ChatTranslator.TranslationRecord("hi", "hi", false, false, false, "RU");
            assertEquals("[coral][[Berik][coral]]:[white] [white]hi[] [lightgray][RU][]",
                ChatTranslator.formatInlineTranslatedMessage("[coral][[Berik][coral]]:[white] ку", inlineRec));
            assertEquals("[white]hi[] [lightgray][RU][]",
                ChatTranslator.formatInlineTranslatedMessage("ку", inlineRec));

            // Pure glossary offline shortcut (0 API quota)
            ChatTranslator.GlossaryMaskResult offlineMask = ChatTranslator.GameGlossary.applyMask("相织布", "zh-CN", "en");
            assertTrue(offlineMask.fullyCovered);
            assertEquals("Phase Fabric", ChatTranslator.GameGlossary.restoreTerms(offlineMask.maskedText, offlineMask.replacements, false));

            // Russian bundle loads cleanly
            ObjectMap<String, String> ruMap = ChatTranslator.GameGlossary.loadKeyToTerm("ru");
            assertFalse(ruMap.isEmpty());
            assertNotNull(ruMap.get("block.thorium-reactor.name"));

            // Hybrid 3-tier glossary:
            // 1. Hard-skipped ultra-generic word ("wave") -> untouched, zero glosses
            ChatTranslator.GlossaryMaskResult waveMask = ChatTranslator.GameGlossary.applyMask("next wave coming", "en", "zh-CN");
            assertEquals(0, waveMask.replacements.size);
            assertEquals(0, waveMask.glossTerms.size);

            // 2. Tier-1 unambiguous term ("Thorium Reactor") -> direct inline MNDTR0 replacement
            ChatTranslator.GlossaryMaskResult reactorMask = ChatTranslator.GameGlossary.applyMask("build a Thorium Reactor now", "en", "zh-CN");
            assertEquals(1, reactorMask.replacements.size);
            assertEquals("钍反应堆", reactorMask.replacements.get(0));
            assertTrue(reactorMask.maskedText.contains("MNDTR0"));

            // 3. Tier-2 dual-meaning single words in a mixed sentence -> sent untouched to MT + smart gold gloss!
            ChatTranslator.GlossaryMaskResult hybridMask = ChatTranslator.GameGlossary.applyMask("build meltdown and flare, lead them north", "en", "zh-CN");
            assertEquals("build meltdown and flare, lead them north", hybridMask.maskedText,
                "Tier-2 terms must stay intact in mixed sentences so MT preserves full context/grammar");
            assertEquals(0, hybridMask.replacements.size);
            assertEquals(3, hybridMask.glossTerms.size);
            assertTrue(hybridMask.glossTerms.contains("熔毁"));
            assertTrue(hybridMask.glossTerms.contains("星辉"));
            assertTrue(hybridMask.glossTerms.contains("铅"));

            // Smart post-processing: already-correct term ("星辉") highlighted inline in gold; missed terms ("熔毁", "铅") appended cleanly!
            String annotatedDisplay = ChatTranslator.GameGlossary.applyGlossAnnotations("建造崩溃和星辉，带他们去北边", hybridMask.glossTerms, true);
            assertEquals("建造崩溃和[#e8d19c]星辉[white]，带他们去北边 [#e8d19c](熔毁 \u00B7 铅)[white]", annotatedDisplay);
            String annotatedPlain = ChatTranslator.GameGlossary.applyGlossAnnotations("建造崩溃和星辉，带他们去北边", hybridMask.glossTerms, false);
            assertEquals("建造崩溃和星辉，带他们去北边 (熔毁 \u00B7 铅)", annotatedPlain);

            // 4. Pure Tier-2 message alone ("meltdown") -> instant offline 0-quota shortcut!
            ChatTranslator.GlossaryMaskResult pureTier2 = ChatTranslator.GameGlossary.applyMask("meltdown", "en", "zh-CN");
            assertTrue(pureTier2.fullyCovered);
            assertEquals("熔毁", ChatTranslator.GameGlossary.restoreTerms(pureTier2.maskedText, pureTier2.replacements, false));

            // 5. Outgoing /tr command parser & aliases
            ChatTranslator.OutgoingTranslateCommand trZh = ChatTranslator.parseOutgoingTranslateCommand("/tr zh need cryo", "");
            assertNotNull(trZh);
            assertTrue(trZh.valid);
            assertEquals("", trZh.chatPrefix);
            assertEquals("zh-CN", trZh.targetLang);
            assertEquals("need cryo", trZh.body);

            ChatTranslator.OutgoingTranslateCommand trTeam = ChatTranslator.parseOutgoingTranslateCommand("/t /tr jp help core", "/t ");
            assertNotNull(trTeam);
            assertTrue(trTeam.valid);
            assertEquals("/t ", trTeam.chatPrefix);
            assertEquals("ja", trTeam.targetLang);
            assertEquals("help core", trTeam.body);

            ChatTranslator.OutgoingTranslateCommand trBadLang = ChatTranslator.parseOutgoingTranslateCommand("/tr zzz hello", "");
            assertNotNull(trBadLang);
            assertFalse(trBadLang.valid);

            ChatTranslator.OutgoingTranslateCommand trMissing = ChatTranslator.parseOutgoingTranslateCommand("/tr", "");
            assertNotNull(trMissing);
            assertFalse(trMissing.valid);

            assertNull(ChatTranslator.parseOutgoingTranslateCommand("/help", ""));

            // 6. HTML entity decoding, 500-byte UTF-8 truncation, & MyMemory limit warning detection
            assertEquals("it's \"a & b\" <c> 'd'", ChatTranslator.decodeHtmlEntities("it&#39;s &quot;a &amp; b&quot; &lt;c&gt; &#x27;d&#x27;"));
            assertEquals("hello", ChatTranslator.truncateUtf8Bytes("hello", 500));
            String longCjk = "需要".repeat(200); // 400 chars = 1200 UTF-8 bytes
            String cutCjk = ChatTranslator.truncateUtf8Bytes(longCjk, ChatTranslator.MAX_QUERY_BYTES);
            assertTrue(cutCjk.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= ChatTranslator.MAX_QUERY_BYTES);
            assertTrue(cutCjk.length() > 0 && cutCjk.length() < longCjk.length());
            String cutToken = ChatTranslator.truncateUtf8Bytes("abcdef MNDTR12", 12);
            assertFalse(cutToken.contains("MNDTR"));
            assertTrue(ChatTranslator.isMyMemoryLimitWarning("MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS FOR TODAY."));
            ChatTranslator.TranslationRecord limitRec = ChatTranslator.parseApiResponse(200,
                "{\"responseStatus\":200,\"responseData\":{\"translatedText\":\"MYMEMORY WARNING: limit\"}}",
                "hello", null);
            assertTrue(limitRec.error);
            assertTrue(ChatTranslator.isDailyLimitReached());
            ChatTranslator.resetProtectionStateForTests();

            // 6b. Prefer Neural MT ("created-by": "MT!") over noisy crowdsourced TM strings (e.g. "ку")
            String kuJson = "{\"responseStatus\":200,\"quotaFinished\":false,"
                + "\"responseData\":{\"translatedText\":\"OR - any item present is enough\"},"
                + "\"matches\":["
                + "{\"created-by\":\"SomeUser\",\"source\":\"ru-RU\",\"translation\":\"OR - any item present is enough\"},"
                + "{\"created-by\":\"MT!\",\"source\":\"ru-RU\",\"translation\":\"hi\"}"
                + "]}";
            ChatTranslator.TranslationRecord kuRec = ChatTranslator.parseApiResponse(200, kuJson, "ку", null);
            assertFalse(kuRec.error);
            assertEquals("hi", kuRec.plainText);
            assertEquals("RU", kuRec.sourceLang);

            // Reject absurdly long non-MT crowdsourced TM bloat for very short chat slang
            String badTmJson = "{\"responseStatus\":200,\"quotaFinished\":false,"
                + "\"responseData\":{\"translatedText\":\"OR - any item present is enough\"},"
                + "\"matches\":[{\"created-by\":\"SomeUser\",\"translation\":\"OR - any item present is enough\"}]}";
            ChatTranslator.TranslationRecord badTmRec = ChatTranslator.parseApiResponse(200, badTmJson, "ку", null);
            assertTrue(badTmRec.error);

            // 6b2. Null/non-string JSON fields must never trigger "Invalid translation response"
            String nullFieldsJson = "{\"responseStatus\":200,\"quotaFinished\":null,\"responseDetails\":null,"
                + "\"responseData\":{\"translatedText\":\"需要冷冻液\"},"
                + "\"matches\":[{\"created-by\":null,\"source\":\"en-GB\",\"translation\":\"需要冷冻液\"}]}";
            ChatTranslator.TranslationRecord nullRec = ChatTranslator.parseApiResponse(200, nullFieldsJson, "need cryofluid", null, "en");
            assertFalse(nullRec.error);
            assertEquals("需要冷冻液", nullRec.plainText);
            assertEquals("EN", nullRec.sourceLang);

            // Concrete source lang resolution avoids Autodetect failures on outgoing /tr
            assertEquals("en", ChatTranslator.resolveSourceLangParam("need cryo", null, "zh-CN", true));
            assertEquals("es", ChatTranslator.detectLatinLanguage("necesito ayuda mañana"));

            // 6c. quotaFinished: true trips daily limit
            ChatTranslator.TranslationRecord quotaRec = ChatTranslator.parseApiResponse(200,
                "{\"responseStatus\":200,\"quotaFinished\":true,\"responseData\":{\"translatedText\":\"hi\"}}",
                "привет", null);
            assertTrue(quotaRec.error);
            assertTrue(ChatTranslator.isDailyLimitReached());
            ChatTranslator.resetProtectionStateForTests();

            // 6d. Circuit breaker opens after 3 consecutive failures and resets on HTTP 200
            ForkQoL.chatAutoTranslate = true;
            assertFalse(ChatTranslator.isCircuitOpen());
            ChatTranslator.recordNetworkOrServerFailure();
            ChatTranslator.recordNetworkOrServerFailure();
            assertFalse(ChatTranslator.isCircuitOpen());
            ChatTranslator.recordNetworkOrServerFailure();
            assertTrue(ChatTranslator.isCircuitOpen());
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: нужен криофлюид", "en"));
            ChatTranslator.parseApiResponse(200, kuJson, "ку", null);
            assertFalse(ChatTranslator.isCircuitOpen());

            // 6e. Local soft daily budget stops auto-translate at 90% (4500 anon / 45000 email)
            ForkQoL.chatTranslateEmail = "";
            ChatTranslator.recordLocalCharsUsed(4500);
            assertTrue(ChatTranslator.isAutoBudgetExhausted());
            assertFalse(ChatTranslator.shouldAutoTranslate("[Alice]: нужен криофлюид", "en"));
            ForkQoL.chatTranslateEmail = "user@example.com";
            assertFalse(ChatTranslator.isAutoBudgetExhausted());

            // 6f. Manual token bucket allows burst of 3 then throttles the 4th
            ChatTranslator.resetProtectionStateForTests();
            assertTrue(ChatTranslator.tryConsumeManualToken());
            assertTrue(ChatTranslator.tryConsumeManualToken());
            assertTrue(ChatTranslator.tryConsumeManualToken());
            assertFalse(ChatTranslator.tryConsumeManualToken());
            ChatTranslator.resetProtectionStateForTests();

            // 7. ForkQoL persistence & resetDefaults
            ForkQoL.chatAutoTranslate = true;
            ForkQoL.chatTranslateTarget = "zh-CN";
            ForkQoL.chatTranslateEmail = "test@example.com";
            ForkQoL.chatTranslateGlossary = false;
            Core.settings.put("qol.chatautotranslate", true);
            Core.settings.put("qol.chattranslatetarget", "zh-CN");
            Core.settings.put("qol.chattranslateemail", "test@example.com");
            Core.settings.put("qol.chattranslateglossary", false);
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.chatAutoTranslate);
            assertEquals("zh-CN", ForkQoL.chatTranslateTarget);
            assertEquals("test@example.com", ForkQoL.chatTranslateEmail);
            assertFalse(ForkQoL.chatTranslateGlossary);
            assertTrue(ForkQoL.isChatTranslateLangSkipped("zh-CN"));

            ForkQoL.resetDefaults();
            assertFalse(ForkQoL.chatAutoTranslate);
            assertEquals("auto", ForkQoL.chatTranslateTarget);
            assertEquals("", ForkQoL.chatTranslateEmail);
            assertTrue(ForkQoL.chatTranslateGlossary);
            assertTrue(ForkQoL.getChatTranslateSkipLangs().isEmpty());
        }finally{
            ChatTranslator.resetProtectionStateForTests();
            ChatTranslator.clearOwnMessages();
            ForkQoL.chatAutoTranslate = prevAuto;
            ForkQoL.chatTranslateTarget = prevTarget;
            ForkQoL.chatTranslateEmail = prevEmail;
            ForkQoL.chatTranslateGlossary = prevGlossary;
            ForkQoL.saveChatTranslateSkipLangs(prevSkip);
            if(Core.settings != null){
                Core.settings.put("qol.chatautotranslate", prevAuto);
                Core.settings.put("qol.chattranslatetarget", prevTarget);
                Core.settings.put("qol.chattranslateemail", prevEmail);
                Core.settings.put("qol.chattranslateglossary", prevGlossary);
            }
        }
    }

    @Test
    void testWatcherRulesHysteresisPersistenceMpBehaviorAndActions(){
        String prevRulesJson = Core.settings != null ? Core.settings.getString(WatcherRules.SETTINGS_KEY, "") : "";
        try{
            // 1. Schmitt-trigger hysteresis (no cooldown timers!)
            assertFalse(WatcherRules.evaluateHysteresis(false, 520f, WatcherRules.CompareOp.lt, 500f, 600f));
            assertTrue(WatcherRules.evaluateHysteresis(false, 490f, WatcherRules.CompareOp.lt, 500f, 600f));
            // Bounces back above trigger (550), MUST stay triggered until relief (600)
            assertTrue(WatcherRules.evaluateHysteresis(true, 550f, WatcherRules.CompareOp.lt, 500f, 600f));
            assertFalse(WatcherRules.evaluateHysteresis(true, 600f, WatcherRules.CompareOp.lt, 500f, 600f));

            assertFalse(WatcherRules.evaluateHysteresis(false, 90f, WatcherRules.CompareOp.gt, 100f, 80f));
            assertTrue(WatcherRules.evaluateHysteresis(false, 110f, WatcherRules.CompareOp.gt, 100f, 80f));
            assertTrue(WatcherRules.evaluateHysteresis(true, 85f, WatcherRules.CompareOp.gt, 100f, 80f));
            assertFalse(WatcherRules.evaluateHysteresis(true, 80f, WatcherRules.CompareOp.gt, 100f, 80f));

            assertTrue(WatcherRules.suggestReliefValue(WatcherRules.CompareOp.lt, 500f) > 500f);
            assertTrue(WatcherRules.suggestReliefValue(WatcherRules.CompareOp.gt, 500f) < 500f);

            // 2. Persistence & sessionOnly cleanup
            SidebarAlerts alerts = new SidebarAlerts();
            alerts.rules.load();
            WatcherRules.WatcherRule globalRule = new WatcherRules.WatcherRule();
            globalRule.name = "Silicon Low";
            globalRule.triggerType = WatcherRules.TriggerType.coreItemAmount;
            globalRule.compareOp = WatcherRules.CompareOp.lt;
            globalRule.triggerValue = 400f;
            globalRule.reliefValue = 500f;
            globalRule.targetName = "silicon";
            alerts.rules.upsertRule(globalRule);

            WatcherRules.WatcherRule sessionRule = new WatcherRules.WatcherRule();
            sessionRule.name = "Temp Wave Watch";
            sessionRule.sessionOnly = true;
            sessionRule.triggerType = WatcherRules.TriggerType.waveReached;
            sessionRule.triggerValue = 20f;
            alerts.rules.upsertRule(sessionRule);

            String saved = alerts.rules.toJson();
            assertTrue(saved.contains("Silicon Low"));
            assertFalse(saved.contains("Temp Wave Watch"));

            alerts.rules.onWorldReset();
            assertNull(alerts.rules.rules.find(r -> "Temp Wave Watch".equals(r.name)));
            assertNotNull(alerts.rules.rules.find(r -> "Silicon Low".equals(r.name)));

            // 3. Built-in rule toggle gating & custom state alert upsert/removal
            WatcherRules.WatcherRule pingRule = alerts.rules.getBuiltIn(SidebarAlerts.AlertKind.playerPing);
            assertNotNull(pingRule);
            pingRule.enabled = false;
            alerts.recordPlayerPing("Alice", 16f, 16f, "help");
            assertEquals(0, alerts.entries.size);
            pingRule.enabled = true;

            alerts.upsertCustomStateAlert("custom.test", SidebarAlerts.Severity.warning, "Low Si", "300", null, false, 0f, 0f);
            assertEquals(1, alerts.entries.size);
            alerts.removeCustomStateAlert("custom.test");
            assertEquals(0, alerts.entries.size);

            // 4. Chat keyword trigger + One-Shot auto-disable
            WatcherRules.WatcherRule kw = new WatcherRules.WatcherRule();
            kw.name = "Grief Alert";
            kw.triggerType = WatcherRules.TriggerType.chatKeyword;
            kw.targetName = "grief";
            kw.flagA = false;
            kw.oneShot = true;
            kw.actionNotify = true;
            alerts.rules.upsertRule(kw);
            alerts.onChatMessage("[Alice]: hello everyone");
            assertEquals(0, alerts.entries.size);
            assertTrue(kw.enabled);
            alerts.onChatMessage("[Alice]: someone is griefing core!");
            assertEquals(1, alerts.entries.size);
            assertFalse(kw.enabled);

            // 5. Sliding-window event counter for MP mass deconstruct / mass overwrite
            ObjectMap<String, LongSeq> win = new ObjectMap<>();
            assertEquals(1, WatcherRules.recordWindowEvent(win, "BadGuy", 1000L, 10_000L));
            assertEquals(2, WatcherRules.recordWindowEvent(win, "BadGuy", 5000L, 10_000L));
            assertEquals(2, WatcherRules.recordWindowEvent(win, "BadGuy", 12_000L, 10_000L)); // 1000ms expired

            // 6. Host-only action guard never executes when not hosting
            WatcherRules.WatcherRule modRule = new WatcherRules.WatcherRule();
            modRule.hostPlayerAction = WatcherRules.HostPlayerAction.kick;
            assertFalse(WatcherRules.executeHostPlayerAction(modRule, null));

            // 7. CombineMode behaviors (Never / Always / Same Target / Nearby / Within Time) & JSON persistence
            SidebarAlerts combAlerts = new SidebarAlerts();
            combAlerts.rules.load();
            combAlerts.recordCustomEventAlert("r.never", SidebarAlerts.Severity.info, "Ping", "1", null, false, 0f, 0f, WatcherRules.CombineMode.never, 60f, "A");
            combAlerts.recordCustomEventAlert("r.never", SidebarAlerts.Severity.info, "Ping", "2", null, false, 0f, 0f, WatcherRules.CombineMode.never, 60f, "A");
            assertEquals(2, combAlerts.entries.size);

            combAlerts.clear();
            combAlerts.recordCustomEventAlert("r.always", SidebarAlerts.Severity.warning, "Alert", "first", null, false, 0f, 0f, WatcherRules.CombineMode.always, 60f, "A");
            combAlerts.recordCustomEventAlert("r.always", SidebarAlerts.Severity.warning, "Alert", "second", null, false, 0f, 0f, WatcherRules.CombineMode.always, 60f, "B");
            assertEquals(1, combAlerts.entries.size);
            assertEquals(2, combAlerts.entries.first().count);
            assertEquals("second", combAlerts.entries.first().detail);

            combAlerts.clear();
            combAlerts.recordCustomEventAlert("r.src", SidebarAlerts.Severity.warning, "Act", "1", null, false, 0f, 0f, WatcherRules.CombineMode.sameSource, 60f, "Alice");
            combAlerts.recordCustomEventAlert("r.src", SidebarAlerts.Severity.warning, "Act", "2", null, false, 0f, 0f, WatcherRules.CombineMode.sameSource, 60f, "Bob");
            combAlerts.recordCustomEventAlert("r.src", SidebarAlerts.Severity.warning, "Act", "3", null, false, 0f, 0f, WatcherRules.CombineMode.sameSource, 60f, "Alice");
            assertEquals(2, combAlerts.entries.size);

            combAlerts.clear();
            combAlerts.recordCustomEventAlert("r.near", SidebarAlerts.Severity.warning, "Hit", "1", null, true, 0f, 0f, WatcherRules.CombineMode.nearby, 10f, null);
            combAlerts.recordCustomEventAlert("r.near", SidebarAlerts.Severity.warning, "Hit", "2", null, true, 40f, 0f, WatcherRules.CombineMode.nearby, 10f, null);
            combAlerts.recordCustomEventAlert("r.near", SidebarAlerts.Severity.warning, "Hit", "3", null, true, 400f, 0f, WatcherRules.CombineMode.nearby, 10f, null);
            assertEquals(2, combAlerts.entries.size);

            combAlerts.clear();
            combAlerts.recordCustomEventAlert("r.time", SidebarAlerts.Severity.info, "Ev", "1", null, false, 0f, 0f, WatcherRules.CombineMode.withinTime, 60f, null);
            combAlerts.recordCustomEventAlert("r.time", SidebarAlerts.Severity.info, "Ev", "2", null, false, 0f, 0f, WatcherRules.CombineMode.withinTime, 60f, null);
            assertEquals(1, combAlerts.entries.size);
            combAlerts.entries.first().triggeredMillis -= 120_000L;
            combAlerts.entries.first().updatedMillis -= 120_000L;
            combAlerts.recordCustomEventAlert("r.time", SidebarAlerts.Severity.info, "Ev", "3", null, false, 0f, 0f, WatcherRules.CombineMode.withinTime, 60f, null);
            assertEquals(2, combAlerts.entries.size);

            // JSON round-trip preserves combineMode & combineParam
            WatcherRules.WatcherRule cmRule = new WatcherRules.WatcherRule();
            cmRule.name = "Combine Test";
            cmRule.combineMode = WatcherRules.CombineMode.withinTime;
            cmRule.combineParam = 45f;
            combAlerts.rules.upsertRule(cmRule);
            String rtJson = combAlerts.rules.toJson();
            SidebarAlerts reloaded = new SidebarAlerts();
            reloaded.rules.load();
            reloaded.rules.loadFromJson(rtJson);
            WatcherRules.WatcherRule found = reloaded.rules.rules.find(r -> "Combine Test".equals(r.name));
            assertNotNull(found);
            assertEquals(WatcherRules.CombineMode.withinTime, found.combineMode);
            assertEquals(45f, found.combineParam, 0.01f);

            // 8. Watcher v2: Trigger metadata, Reactor hysteresis, Presets, Built-in parity, Discrete non-stick, Test fire
            assertTrue(WatcherRules.TriggerType.builtinEffectDedupEmergency.isSystemOnly());
            assertTrue(WatcherRules.TriggerType.builtinServerOverlayBlocked.isSystemOnly());
            assertFalse(WatcherRules.TriggerType.builtinPowerDeficit.isSystemOnly());
            assertFalse(WatcherRules.TriggerType.chatKeyword.supportsLocation());
            assertTrue(WatcherRules.TriggerType.mpMassDeconstruct.supportsLocation());
            assertFalse(WatcherRules.TriggerType.coreItemAmount.supportsCombine());
            assertTrue(WatcherRules.TriggerType.mpMassDeconstruct.supportsCombine());

            // Reactor Danger hysteresis (cryo < 20 triggers, holds until >= 30; heat > 40 triggers, holds until <= 30)
            assertFalse(WatcherRules.evaluateReactorDangerHysteresis(false, 25f, 35f, 20f, 30f, 40f, 30f));
            assertTrue(WatcherRules.evaluateReactorDangerHysteresis(false, 18f, 10f, 20f, 30f, 40f, 30f));
            assertTrue(WatcherRules.evaluateReactorDangerHysteresis(true, 25f, 10f, 20f, 30f, 40f, 30f));
            assertFalse(WatcherRules.evaluateReactorDangerHysteresis(true, 30f, 20f, 20f, 30f, 40f, 30f));
            assertTrue(WatcherRules.evaluateReactorDangerHysteresis(false, 90f, 45f, 20f, 30f, 40f, 30f));
            assertTrue(WatcherRules.evaluateReactorDangerHysteresis(true, 90f, 35f, 20f, 30f, 40f, 30f));
            assertFalse(WatcherRules.evaluateReactorDangerHysteresis(true, 90f, 30f, 20f, 30f, 40f, 30f));

            // Discrete custom rule does not stay stuck on ACTIVE (triggered = false)
            SidebarAlerts v2Alerts = new SidebarAlerts();
            v2Alerts.rules.load();
            WatcherRules.WatcherRule chatRule = WatcherRules.createPreset("mention");
            chatRule.targetName = "beacon";
            chatRule.flagA = false;
            v2Alerts.rules.upsertRule(chatRule);
            v2Alerts.onChatMessage("[Bob]: check the beacon");
            assertEquals(1, v2Alerts.entries.size);
            assertFalse(chatRule.triggered);
            assertEquals(0, v2Alerts.rules.triggeredCount());

            // Built-in parity: custom severity, actionNotify=false silent mode, removeAlertsForKind
            WatcherRules.WatcherRule pingBi = v2Alerts.rules.getBuiltIn(SidebarAlerts.AlertKind.playerPing);
            assertNotNull(pingBi);
            pingBi.notifySeverity = SidebarAlerts.Severity.critical;
            v2Alerts.recordPlayerPing("Carol", 32f, 32f, "push");
            SidebarAlerts.AlertEntry pingEntry = v2Alerts.entries.find(e -> e.kind == SidebarAlerts.AlertKind.playerPing);
            assertNotNull(pingEntry);
            assertEquals(SidebarAlerts.Severity.critical, pingEntry.severity);
            v2Alerts.removeAlertsForKind(SidebarAlerts.AlertKind.playerPing);
            assertNull(v2Alerts.entries.find(e -> e.kind == SidebarAlerts.AlertKind.playerPing));

            v2Alerts.clear();
            pingBi.actionNotify = false;
            v2Alerts.recordPlayerPing("Dave", 48f, 48f, "silent");
            assertEquals(0, v2Alerts.entries.size);
            pingBi.actionNotify = true;

            // Presets & conditionSummaryText & safe testFireRule
            WatcherRules.WatcherRule siPreset = WatcherRules.createPreset("silicon");
            assertEquals("Low Silicon", siPreset.name);
            assertTrue(siPreset.conditionSummaryText().contains("< 500"));
            assertFalse(siPreset.conditionSummaryText().contains("->"));
            assertFalse(siPreset.conditionSummaryText().contains("rel "));
            siPreset.oneShot = true;
            siPreset.actionSendChat = true;
            siPreset.chatMessage = WatcherRules.WatcherRule.DEFAULT_CHAT_TEMPLATE;
            v2Alerts.rules.testFireRule(siPreset, v2Alerts);
            assertEquals(1, v2Alerts.entries.size);
            assertTrue(v2Alerts.entries.first().title.contains("(Test)"));
            assertTrue(siPreset.enabled);

            // Legacy removed trigger ("specificTile") is cleanly skipped on load instead of mutating
            String legacyJson = "[{\"id\":\"custom.legacy\",\"builtIn\":false,\"name\":\"Old Tile\",\"triggerType\":\"specificTile\"}]";
            SidebarAlerts legacyAlerts = new SidebarAlerts();
            legacyAlerts.rules.load();
            legacyAlerts.rules.loadFromJson(legacyJson);
            assertNull(legacyAlerts.rules.rules.find(r -> "custom.legacy".equals(r.id)));

            // packAlertLines keeps each complete piece of information unbroken on one line
            arc.func.Floatf<String> charLen = s -> s.replaceAll("\\[[^\\]]*\\]", "").length();
            Seq<String> oneLine = LeftSidebarFragment.packAlertLines("Power", "Down 45s", "ffd37f", 40f, charLen);
            assertEquals(1, oneLine.size);

            Seq<String> twoLines = LeftSidebarFragment.packAlertLines("Reactor Danger", "Cryo 15% \u00B7 Heat 48%", "ff6e6e", 26f, charLen);
            assertEquals(2, twoLines.size);
            assertTrue(twoLines.get(0).contains("Reactor Danger"));
            assertTrue(twoLines.get(1).contains("Cryo 15%") && twoLines.get(1).contains("Heat 48%"));

            Seq<String> threeLines = LeftSidebarFragment.packAlertLines("Deficit", "Down 1m 20s \u00B7 -420/s", "ffd37f", 16f, charLen);
            assertEquals(3, threeLines.size);
            assertTrue(threeLines.get(0).contains("Deficit"));
            assertTrue(threeLines.get(1).contains("Down 1m 20s"));
            assertTrue(threeLines.get(2).contains("-420/s"));

            // 9. Unsaved dirty detection, built-in Reset factory defaults, multi-unit ALL hysteresis, Always tracker, customName persistence
            WatcherRules.WatcherRule orig = WatcherRules.createPreset("silicon");
            WatcherRules.WatcherRule clone = orig.copy();
            assertTrue(orig.contentEquals(clone));
            clone.triggerValue = 750f;
            assertFalse(orig.contentEquals(clone));

            WatcherRules.WatcherRule biDef = WatcherRules.createBuiltInDefault(WatcherRules.TriggerType.builtinPlayerPing);
            assertNotNull(biDef);
            assertEquals("Player Pings", biDef.name);
            assertEquals(SidebarAlerts.Severity.info, biDef.notifySeverity);
            assertEquals(WatcherRules.CombineMode.sameSource, biDef.combineMode);

            // Multi-unit deduplication & ALL-selected-must-satisfy hysteresis
            Seq<mindustry.type.UnitType> multi = WatcherRules.findUnitTypes("poly,mega,poly");
            assertEquals(2, multi.size);
            assertFalse(WatcherRules.evaluateAllUnitsHysteresis(false, new int[]{5, 12}, WatcherRules.CompareOp.gte, 10f, 8f));
            assertTrue(WatcherRules.evaluateAllUnitsHysteresis(false, new int[]{10, 12}, WatcherRules.CompareOp.gte, 10f, 8f));
            assertTrue(WatcherRules.evaluateAllUnitsHysteresis(true, new int[]{9, 10}, WatcherRules.CompareOp.gte, 10f, 8f));
            assertFalse(WatcherRules.evaluateAllUnitsHysteresis(true, new int[]{8, 10}, WatcherRules.CompareOp.gte, 10f, 8f));
            assertTrue(WatcherRules.evaluateAllUnitsHysteresis(false, new int[]{0, 0}, WatcherRules.CompareOp.always, 0f, 0f));

            // Always tracker excluded from alarm active count & hasCritical
            SidebarAlerts trAlerts = new SidebarAlerts();
            trAlerts.rules.load();
            WatcherRules.WatcherRule tracker = new WatcherRules.WatcherRule();
            tracker.name = "Builders";
            tracker.customName = true;
            tracker.triggerType = WatcherRules.TriggerType.unitCount;
            tracker.compareOp = WatcherRules.CompareOp.always;
            tracker.targetName = "poly,mega";
            tracker.triggered = true;
            assertTrue(tracker.isAlwaysTracker());
            trAlerts.rules.upsertRule(tracker);
            assertEquals(0, trAlerts.rules.triggeredCount());

            Seq<SidebarAlerts.MetricChip> chips = Seq.with(
                new SidebarAlerts.MetricChip(null, "8", false),
                new SidebarAlerts.MetricChip(null, "24", true)
            );
            trAlerts.upsertCustomStateAlert(tracker.id, SidebarAlerts.Severity.critical, "Builders", "", null, false, 0f, 0f, chips, true);
            assertFalse(trAlerts.hasCritical());
            assertEquals(2, trAlerts.entries.first().metricChips.size);
            assertTrue(trAlerts.entries.first().metricChips.get(1).atCap);

            // customName JSON persistence
            String customJson = trAlerts.rules.toJson();
            SidebarAlerts trReload = new SidebarAlerts();
            trReload.rules.load();
            trReload.rules.loadFromJson(customJson);
            WatcherRules.WatcherRule reloadedTracker = trReload.rules.rules.find(r -> "Builders".equals(r.name));
            assertNotNull(reloadedTracker);
            assertTrue(reloadedTracker.customName);
            assertEquals(WatcherRules.CompareOp.always, reloadedTracker.compareOp);

            // 10. Per-watcher scale clamping & JSON round-trip, multi-item ALL hysteresis, equal-width grid columns
            WatcherRules.WatcherRule scaledRule = WatcherRules.createPreset("silicon");
            scaledRule.scalePct = 50;
            assertEquals(0.80f, scaledRule.scale(), 0.001f);
            scaledRule.scalePct = 200;
            assertEquals(1.40f, scaledRule.scale(), 0.001f);
            scaledRule.scalePct = 130;
            assertEquals(1.30f, scaledRule.scale(), 0.001f);
            scaledRule.name = "Scaled Si";
            trAlerts.rules.upsertRule(scaledRule);
            trAlerts.upsertCustomStateAlert(scaledRule.id, SidebarAlerts.Severity.info, "Scaled Si", "", null, false, 0f, 0f, null, false);
            assertEquals(1.30f, trAlerts.entries.find(e -> scaledRule.id.equals(e.ruleId)).scale, 0.001f);

            String scaledJson = trAlerts.rules.toJson();
            SidebarAlerts scaledReload = new SidebarAlerts();
            scaledReload.rules.load();
            scaledReload.rules.loadFromJson(scaledJson);
            WatcherRules.WatcherRule reloadedScaled = scaledReload.rules.rules.find(r -> "Scaled Si".equals(r.name));
            assertNotNull(reloadedScaled);
            assertEquals(130, reloadedScaled.scalePct);

            Seq<mindustry.type.Item> multiItems = WatcherRules.findItems("silicon,graphite,silicon");
            assertEquals(2, multiItems.size);
            assertFalse(WatcherRules.evaluateAllFloatsHysteresis(false, new float[]{400f, 600f}, WatcherRules.CompareOp.lt, 500f, 575f));
            assertTrue(WatcherRules.evaluateAllFloatsHysteresis(false, new float[]{400f, 450f}, WatcherRules.CompareOp.lt, 500f, 575f));
            assertTrue(WatcherRules.evaluateAllFloatsHysteresis(true, new float[]{520f, 450f}, WatcherRules.CompareOp.lt, 500f, 575f));
            assertFalse(WatcherRules.evaluateAllFloatsHysteresis(true, new float[]{580f, 450f}, WatcherRules.CompareOp.lt, 500f, 575f));
            assertTrue(WatcherRules.evaluateAllFloatsHysteresis(false, new float[]{0f, 9999f}, WatcherRules.CompareOp.always, 0f, 0f));

            assertEquals(1, LeftSidebarFragment.computeEqualGridColumns(1, 60f, 200f));
            assertEquals(2, LeftSidebarFragment.computeEqualGridColumns(2, 60f, 200f));
            assertEquals(3, LeftSidebarFragment.computeEqualGridColumns(3, 60f, 200f));
            assertEquals(3, LeftSidebarFragment.computeEqualGridColumns(6, 60f, 200f));
            assertEquals(1, LeftSidebarFragment.computeEqualGridColumns(4, 120f, 100f));

            // 11. Core item HUD columns clamping/reset, MDTS version label, single-linkage block destruction clustering
            int prevCols = Core.settings.getInt("qol.coreitemcols", 4);
            try{
                Core.settings.put("qol.coreitemcols", 20);
                ForkQoL.syncFromSettings();
                assertEquals(10, ForkQoL.coreItemCols);
                Core.settings.put("qol.coreitemcols", 1);
                ForkQoL.syncFromSettings();
                assertEquals(2, ForkQoL.coreItemCols);
                ForkQoL.resetDefaults();
                assertEquals(4, ForkQoL.coreItemCols);
            }finally{
                Core.settings.put("qol.coreitemcols", prevCols);
                ForkQoL.syncFromSettings();
            }

            assertTrue(Version.mdtsLabel().startsWith("MDTS "));

            SidebarAlerts chainAlerts = new SidebarAlerts();
            chainAlerts.rules.load();
            chainAlerts.rules.getBuiltIn(SidebarAlerts.AlertKind.blocksDestroyed).triggerValue = 0f;
            float t = Vars.tilesize;
            chainAlerts.recordBlockDestroyed(null, 0f, 0f);
            chainAlerts.recordBlockDestroyed(null, 10f * t, 0f);
            assertEquals(1, chainAlerts.entries.size);
            // C is 20t from A and 15t from centroid (5t,0), both > 14t, but only 10t from B -> must chain into same cluster!
            chainAlerts.recordBlockDestroyed(null, 20f * t, 0f);
            assertEquals(1, chainAlerts.entries.size);
            assertEquals(3, chainAlerts.entries.first().count);
            assertEquals(10f * t, chainAlerts.entries.first().worldX, 0.1f);
            // Far block D at 50t creates a 2nd entry
            chainAlerts.recordBlockDestroyed(null, 50f * t, 0f);
            assertEquals(2, chainAlerts.entries.size);

            // 12. Default ON/OFF vs current-match override & Option A default-OFF example watchers
            Seq<WatcherRules.WatcherRule> examples = WatcherRules.createExampleRules();
            assertEquals(4, examples.size);
            for(WatcherRules.WatcherRule ex : examples){
                assertFalse(ex.defaultEnabled);
                assertFalse(ex.enabled);
                assertFalse(ex.builtIn);
            }
            assertNull(chainAlerts.rules.getBuiltIn(SidebarAlerts.AlertKind.powerDeficit).triggerType == WatcherRules.TriggerType.builtinCoreAttack ? "" : null);

            WatcherRules.WatcherRule defRule = new WatcherRules.WatcherRule();
            defRule.name = "Default Toggle Test";
            defRule.defaultEnabled = true;
            defRule.enabled = true;
            chainAlerts.rules.upsertRule(defRule);
            // Toggle OFF for current match only -> JSON still stores defaultEnabled=true, world reset restores ON
            defRule.enabled = false;
            String defJson = chainAlerts.rules.toJson();
            SidebarAlerts defReload = new SidebarAlerts();
            defReload.rules.load();
            defReload.rules.loadFromJson(defJson);
            WatcherRules.WatcherRule reloadedDef = defReload.rules.rules.find(r -> "Default Toggle Test".equals(r.name));
            assertNotNull(reloadedDef);
            assertTrue(reloadedDef.defaultEnabled);
            assertTrue(reloadedDef.enabled);

            chainAlerts.rules.onWorldReset();
            assertTrue(defRule.enabled);
        }finally{
            if(Core.settings != null){
                Core.settings.put(WatcherRules.SETTINGS_KEY, prevRulesJson);
            }
        }
    }

    @Test
    void testPlayerPingTitleColorTagBalancingAndNearbyRecencyWindow(){
        // 1. Player Ping title color preserves bright colors, lifts dark colors, and defaults null to white
        SidebarAlerts.AlertEntry pingEntry = new SidebarAlerts.AlertEntry(1, SidebarAlerts.AlertKind.playerPing, SidebarAlerts.Severity.info, false);
        pingEntry.iconTint = arc.graphics.Color.cyan;
        assertEquals(arc.graphics.Color.cyan, LeftSidebarFragment.resolveAlertTitleColor(pingEntry, arc.graphics.Color.green));

        pingEntry.iconTint = new arc.graphics.Color(0.05f, 0.05f, 0.05f, 1f);
        arc.graphics.Color lifted = LeftSidebarFragment.resolveAlertTitleColor(pingEntry, arc.graphics.Color.green);
        assertTrue(lifted.r > 0.25f);

        pingEntry.iconTint = null;
        assertEquals(arc.graphics.Color.white, LeftSidebarFragment.resolveAlertTitleColor(pingEntry, arc.graphics.Color.green));

        SidebarAlerts.AlertEntry blockEntry = new SidebarAlerts.AlertEntry(2, SidebarAlerts.AlertKind.blocksDestroyed, SidebarAlerts.Severity.warning, false);
        assertEquals(arc.graphics.Color.orange, LeftSidebarFragment.resolveAlertTitleColor(blockEntry, arc.graphics.Color.orange));

        // 2. Unclosed color tag counting & packAlertLines balancing
        assertEquals(0, LeftSidebarFragment.countUnclosedColorTags("Alice[]"));
        assertEquals(1, LeftSidebarFragment.countUnclosedColorTags("[red]A[blue]B[]"));
        assertEquals(0, LeftSidebarFragment.countUnclosedColorTags("[[escaped]]"));

        Seq<String> packed = LeftSidebarFragment.packAlertLines("[red]A[blue]B[]", "Defend", "ffffff", 200f, s -> s.length());
        assertFalse(packed.isEmpty());
        assertTrue(packed.get(0).startsWith("[#ffffff][red]A[blue]B[][][]"));

        // 3. Nearby combine mode respects 30-second recency window (NEARBY_COMBINE_WINDOW_MS)
        SidebarAlerts nearbyAlerts = new SidebarAlerts();
        nearbyAlerts.rules.load();
        nearbyAlerts.recordCustomEventAlert("r.nearwin", SidebarAlerts.Severity.warning, "Hit", "1", null, true, 0f, 0f, WatcherRules.CombineMode.nearby, 10f, null);
        nearbyAlerts.recordCustomEventAlert("r.nearwin", SidebarAlerts.Severity.warning, "Hit", "2", null, true, 32f, 0f, WatcherRules.CombineMode.nearby, 10f, null);
        assertEquals(1, nearbyAlerts.entries.size);

        nearbyAlerts.entries.first().updatedMillis -= SidebarAlerts.NEARBY_COMBINE_WINDOW_MS + 1000L;
        nearbyAlerts.recordCustomEventAlert("r.nearwin", SidebarAlerts.Severity.warning, "Hit", "3", null, true, 32f, 0f, WatcherRules.CombineMode.nearby, 10f, null);
        assertEquals(2, nearbyAlerts.entries.size);
    }

    @Test
    void testRangeViewerControllerHoldTapResizeSpinAndGeometry(){
        var ctrl = new mindustry.graphics.RangeViewerOverlay.Controller();
        assertFalse(ctrl.isActive());
        assertFalse(ctrl.isHolding());
        assertEquals(mindustry.graphics.RangeViewerOverlay.DEFAULT_RADIUS_TILES, ctrl.probeRadiusTiles(), 1e-4f);

        // 1. OFF -> tap (no scroll) => turns ON and stays ON after release
        assertFalse(ctrl.update(true, 0f, 0.25f, false));
        assertTrue(ctrl.isActive());
        assertTrue(ctrl.isHolding());
        float spinAfterHold = ctrl.dashSpinDeg();
        assertEquals(mindustry.graphics.RangeViewerOverlay.SPIN_DEG_PER_SEC * 0.25f, spinAfterHold, 0.01f, "Dashed indicator must spin smoothly while key is held");
        assertFalse(ctrl.update(false, 0f, 0.25f, false));
        assertTrue(ctrl.isActive(), "Tap from OFF must leave Range Viewer ON");
        assertFalse(ctrl.isHolding());
        // Not held => dash spin stays stationary
        assertFalse(ctrl.update(false, 0f, 0.5f, false));
        assertEquals(spinAfterHold, ctrl.dashSpinDeg(), 1e-4f);

        // 2. ON -> hold + scroll => resizes probe and STAYS ON on release!
        float beforeRad = ctrl.probeRadiusTiles();
        assertTrue(ctrl.update(true, 1f, 0.1f, false));
        assertTrue(ctrl.probeRadiusTiles() > beforeRad);
        assertTrue(ctrl.wasResizedDuringHold());
        assertFalse(ctrl.update(false, 0f, 0.1f, false));
        assertTrue(ctrl.isActive(), "Releasing after resizing while ON must NOT toggle OFF");

        // 3. ON -> hold without scrolling => toggles OFF on release
        assertFalse(ctrl.update(true, 0f, 0.1f, false));
        assertTrue(ctrl.isActive());
        assertFalse(ctrl.update(false, 0f, 0.1f, false));
        assertFalse(ctrl.isActive(), "Tap without resizing while ON must toggle OFF");

        // 4. OFF -> hold + scroll => turns ON immediately, resizes, stays ON on release
        float r0 = ctrl.probeRadiusTiles();
        assertTrue(ctrl.update(true, -1f, 0.1f, false));
        assertTrue(ctrl.isActive());
        assertTrue(ctrl.probeRadiusTiles() < r0);
        assertFalse(ctrl.update(false, 0f, 0.1f, false));
        assertTrue(ctrl.isActive());

        // 5. Input blocked (dialog/chat) while holding cancels hold without toggling OFF
        assertFalse(ctrl.update(true, 0f, 0.1f, false));
        assertTrue(ctrl.isHolding());
        assertFalse(ctrl.update(true, 0f, 0.1f, true));
        assertFalse(ctrl.isHolding());
        assertTrue(ctrl.isActive());

        // 6. Probe circle hit geometry (normal range, probe radius, minRange deadzone)
        assertTrue(mindustry.graphics.RangeViewerOverlay.canHitProbeCircle(0f, 0f, 100f, 0f, 120f, 0f, 25f));
        assertFalse(mindustry.graphics.RangeViewerOverlay.canHitProbeCircle(0f, 0f, 100f, 0f, 130f, 0f, 25f));
        // Completely inside minRange deadzone -> cannot hit
        assertFalse(mindustry.graphics.RangeViewerOverlay.canHitProbeCircle(0f, 0f, 200f, 80f, 20f, 0f, 40f));
        // Probe circle overlaps outer edge of minRange -> CAN hit
        assertTrue(mindustry.graphics.RangeViewerOverlay.canHitProbeCircle(0f, 0f, 200f, 80f, 50f, 0f, 40f));

        // 7. Dashed line starts on probe circle edge when threat is outside
        arc.math.geom.Vec2 edge = mindustry.graphics.RangeViewerOverlay.computeEdgeStartPoint(100f, 100f, 40f, 300f, 100f, new arc.math.geom.Vec2());
        assertEquals(140f, edge.x, 1e-3f);
        assertEquals(100f, edge.y, 1e-3f);

        // Threat inside probe circle falls back cleanly to cursor center
        arc.math.geom.Vec2 inside = mindustry.graphics.RangeViewerOverlay.computeEdgeStartPoint(100f, 100f, 40f, 115f, 100f, new arc.math.geom.Vec2());
        assertEquals(100f, inside.x, 1e-3f);
        assertEquals(100f, inside.y, 1e-3f);

        // Off-screen ray clipping stays within padded camera bounds
        arc.math.geom.Rect cam = new arc.math.geom.Rect(0f, 0f, 200f, 100f);
        arc.math.geom.Vec2 clipped = mindustry.graphics.RangeViewerOverlay.clipRayToRect(100f, 50f, 500f, 50f, cam, 10f, new arc.math.geom.Vec2());
        assertEquals(190f, clipped.x, 1e-3f);
        assertEquals(50f, clipped.y, 1e-3f);

        // 8. Shared Range Overlay Opacity setting sync & clamping [10%, 100%]
        int prevOp = Core.settings.getInt("qol.rangeopacity", 80);
        try{
            Core.settings.put("qol.rangeopacity", 45);
            ForkQoL.syncFromSettings();
            assertEquals(0.45f, ForkQoL.rangeOpacity, 1e-4f);

            Core.settings.put("qol.rangeopacity", 0);
            ForkQoL.syncFromSettings();
            assertEquals(0.10f, ForkQoL.rangeOpacity, 1e-4f);

            Core.settings.put("qol.rangeopacity", 250);
            ForkQoL.syncFromSettings();
            assertEquals(1.00f, ForkQoL.rangeOpacity, 1e-4f);
        }finally{
            Core.settings.put("qol.rangeopacity", prevOp);
            ForkQoL.syncFromSettings();
        }
    }

    @Test
    void testAllowCampaignBlocksRuleAndLandingPadInfiniteSupplyInCustomGame(){
        var prevState = Vars.state.getState();
        var prevRules = Vars.state.rules;
        float prevDelta = arc.util.Time.delta;
        try{
            arc.util.Time.delta = 1f;
            mindustry.world.Tiles tiles = Vars.world.resize(12, 12);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 12; x++){
                for(int y = 0; y < 12; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            Rules rules = new Rules();
            assertFalse(rules.allowCampaignBlocks, "allowCampaignBlocks must default to false for vanilla compatibility");
            String defaultJson = mindustry.io.JsonIO.write(rules);
            assertFalse(defaultJson.contains("allowCampaignBlocks"), "Default false rule should not pollute vanilla JSON");

            rules.planet = Planets.serpulo;
            rules.sector = null; // custom game (non-campaign)
            Vars.state.rules = rules;
            Vars.state.set(mindustry.core.GameState.State.playing);

            // Disabled in custom game: campaign-only blocks hidden & landing pad not configurable by player team
            assertFalse(mindustry.world.meta.BuildVisibility.campaignOnly.visible());
            assertFalse(mindustry.world.meta.BuildVisibility.notLegacyLaunchPadOnly.visible());
            assertFalse(mindustry.world.meta.BuildVisibility.legacyLaunchPadOnly.visible());

            Vars.world.tile(6, 6).setBlock(Blocks.landingPad, Team.sharded, 0);
            var pad = (mindustry.world.blocks.campaign.LandingPad.LandingPadBuild)Vars.world.tile(6, 6).build;
            assertFalse(pad.accessible());

            // Enabled via custom rule: JSON round-trip preserves true, all 4 campaign buildings visible, landing pad accessible & infinite supply!
            rules.allowCampaignBlocks = true;
            Rules roundTrip = mindustry.io.JsonIO.read(Rules.class, mindustry.io.JsonIO.write(rules));
            assertTrue(roundTrip.allowCampaignBlocks);

            assertTrue(mindustry.world.meta.BuildVisibility.campaignOnly.visible());
            assertTrue(mindustry.world.meta.BuildVisibility.notLegacyLaunchPadOnly.visible());
            assertTrue(mindustry.world.meta.BuildVisibility.legacyLaunchPadOnly.visible());
            assertTrue(Blocks.landingPad.isVisible());
            assertTrue(Blocks.launchPad.isVisible());
            assertTrue(Blocks.advancedLaunchPad.isVisible());
            assertTrue(Blocks.interplanetaryAccelerator.isVisible());

            assertTrue(pad.accessible());
            assertTrue(pad.isFake(), "LandingPad in custom game must act as infinite supply source");

            // Configure item & supply water -> pod lands and delivers full itemCapacity (100) repeatedly
            pad.configureAny(Items.titanium);
            assertEquals(Items.titanium, pad.config);

            var padBlock = (mindustry.world.blocks.campaign.LandingPad)Blocks.landingPad;
            pad.liquids.add(padBlock.consumeLiquid, padBlock.liquidCapacity);
            pad.updateConsumption();
            assertTrue(pad.efficiency > 0f);

            // Trigger landing + simulate arrival
            pad.updateTile();
            assertEquals(Items.titanium, pad.arriving, "Landing pad should initiate pod arrival automatically in custom game");

            for(int step = 0; step < 200 && pad.arriving != null; step++){
                pad.updateTile();
            }
            assertNull(pad.arriving);
            assertEquals(padBlock.itemCapacity, pad.items.get(Items.titanium), "Pod landing must deliver full stack of configured item");

            // Empty pad, refill water, let cooldown finish -> second pod lands automatically (infinite supply)
            pad.items.clear();
            pad.liquids.add(padBlock.consumeLiquid, padBlock.liquidCapacity);
            pad.updateConsumption();
            for(int step = 0; step < 220 && pad.arriving == null; step++){
                pad.updateTile();
            }
            assertEquals(Items.titanium, pad.arriving, "Landing pad must continue receiving infinite pods after cooldown");

            // PausedDialog bottom-left Rules button: always visible in solo/hosted custom games even when allowEditRules is false,
            // while remaining hidden in campaign unless allowEditRules is explicitly enabled.
            rules.allowEditRules = false;
            rules.sector = null;
            assertTrue(mindustry.ui.dialogs.PausedDialog.canShowInGameRulesButton(),
                "Custom games should always allow editing rules in solo/hosted pause menu");

            rules.sector = new Sector(Planets.serpulo, Planets.serpulo.grid.tiles[0]);
            assertFalse(mindustry.ui.dialogs.PausedDialog.canShowInGameRulesButton(),
                "Campaign sectors must remain protected when allowEditRules is false");

            rules.allowEditRules = true;
            assertTrue(mindustry.ui.dialogs.PausedDialog.canShowInGameRulesButton());
        }finally{
            arc.util.Time.delta = prevDelta;
            Vars.state.rules = prevRules;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testMindustrySBrandingStudioRenderingAndUnifiedOutline(){
        var templateFile = Core.files.internal("sprites/mindustrys-s-template.png");
        var bakedIconFile = Core.files.internal("icons/icon.png");
        assertTrue(templateFile.exists(), "mindustrys-s-template.png must exist in core assets");
        assertTrue(bakedIconFile.exists(), "Baked icons/icon.png must exist in core assets");

        var template = new arc.graphics.Pixmap(templateFile);
        var bakedIcon = new arc.graphics.Pixmap(bakedIconFile);
        try{
            assertEquals(86, template.width);
            assertEquals(107, template.height);
            assertEquals(256, bakedIcon.width);
            assertEquals(256, bakedIcon.height);
            assertEquals(0, bakedIcon.get(4, 4) & 0xff, "Baked startup icon corners must be transparent");
            assertEquals(255, bakedIcon.get(128, 128) & 0xff, "Baked startup icon center must be opaque");

            // 1. Trimmed wire modes & defaults
            assertArrayEquals(new String[]{"mt3", "mt2", "clean"}, mindustry.ui.MindustrySBranding.WIRE_MODES);
            mindustry.ui.MindustrySBranding.resetDefaults();
            assertEquals(mindustry.ui.MindustrySBranding.MATERIAL_ROLLING, mindustry.ui.MindustrySBranding.materialId);
            assertEquals("machined", mindustry.ui.MindustrySBranding.effectiveIconMaterial(),
                "Rolling mode must keep steady Machined Alloy taskbar icon");
            assertEquals("mt3", mindustry.ui.MindustrySBranding.wireMode);
            assertEquals("engraved", mindustry.ui.MindustrySBranding.wireFinish);
            assertEquals(0xffd37f, mindustry.ui.MindustrySBranding.faceRgb);
            assertTrue(mindustry.ui.MindustrySBranding.iconPlanar);

            // 2. All 4 single-color palette recipes must preserve unified vanilla #444444 outline,
            //    and Complementary must produce a distinct wire color from Tone-on-Tone
            var monoPal = mindustry.ui.MindustrySBranding.computeGeneratedPalette(0x28b885, "mono");
            var compPal = mindustry.ui.MindustrySBranding.computeGeneratedPalette(0x28b885, "comp");
            assertNotEquals(monoPal.wire, compPal.wire, "Complementary recipe must give opposite-hue wire color");
            for(String recipe : mindustry.ui.MindustrySBranding.RECIPE_IDS){
                var pal = mindustry.ui.MindustrySBranding.computeGeneratedPalette(0x28b885, recipe);
                assertEquals(mindustry.ui.MindustrySBranding.VANILLA_OUTLINE_RGB, pal.outline,
                    "Recipe " + recipe + " must keep unified vanilla #444444 outline");
            }

            // 3. Render all 9 physical materials in Depth (86x107) and Planar (86x96) and verify unified #444444 outline
            var pal = mindustry.ui.MindustrySBranding.computeGeneratedPalette(0xffd37f, "mono");
            for(String matId : mindustry.ui.MindustrySBranding.RENDER_MATERIAL_IDS){
                var depthPix = mindustry.ui.MindustrySBranding.renderEmblemPixmap(
                    template, pal, matId, "mt3", "engraved", 0.46f, false, false);
                var planarPix = mindustry.ui.MindustrySBranding.renderEmblemPixmap(
                    template, pal, matId, "mt3", "engraved", 0.46f, true, false);
                try{
                    assertEquals(86, depthPix.width);
                    assertEquals(107, depthPix.height);
                    assertEquals(86, planarPix.width);
                    assertEquals(96, planarPix.height);

                    int outPixel = depthPix.get(40, 2);
                    assertEquals(0x44, (outPixel >>> 24) & 0xff, "Unified R outline mismatch for " + matId);
                    assertEquals(0x44, (outPixel >>> 16) & 0xff, "Unified G outline mismatch for " + matId);
                    assertEquals(0x44, (outPixel >>> 8) & 0xff, "Unified B outline mismatch for " + matId);
                    assertEquals(0xff, outPixel & 0xff, "Unified solid outline alpha mismatch for " + matId);

                    int facePixel = depthPix.get(40, 14);
                    if("glass".equals(matId) || "frosted".equals(matId)){
                        assertTrue((facePixel & 0xff) > 40 && (facePixel & 0xff) < 250,
                            "Glass material " + matId + " must remain translucent on face interior");
                    }else{
                        assertEquals(255, facePixel & 0xff,
                            "Opaque material " + matId + " must have solid alpha on face interior");
                    }
                }finally{
                    depthPix.dispose();
                    planarPix.dispose();
                }
            }

            // 4. Rolling diagonal light-sweep transition keeps #444444 outline locked and blends from -> to cleanly,
            //    and lifted Obsidian stays well above pure pitch-black on both face and 3D shade
            var obsPix = mindustry.ui.MindustrySBranding.renderEmblemPixmap(
                template, pal, "obsidian", "mt3", "engraved", 0.46f, false, false);
            var glassPix = mindustry.ui.MindustrySBranding.renderEmblemPixmap(
                template, pal, "glass", "mt3", "engraved", 0.46f, false, false);
            var blendPix = new arc.graphics.Pixmap(86, 107);
            try{
                int obsFace = obsPix.get(40, 14);
                int obsFaceLum = (((obsFace >>> 24) & 0xff) + ((obsFace >>> 16) & 0xff) + ((obsFace >>> 8) & 0xff)) / 3;
                assertTrue(obsFaceLum >= 50, "Lifted obsidian face must not collapse into pitch black (lum=" + obsFaceLum + ")");

                int obsExt = obsPix.get(40, 92);
                int obsExtLum = (((obsExt >>> 24) & 0xff) + ((obsExt >>> 16) & 0xff) + ((obsExt >>> 8) & 0xff)) / 3;
                assertTrue(obsExtLum >= 40, "Lifted obsidian 3D shade must stay sculpted above pitch black (lum=" + obsExtLum + ")");

                mindustry.ui.MindustrySBranding.blendDiagonalLightSweep(obsPix, glassPix, template, 0f, blendPix);
                assertEquals(obsPix.get(40, 14), blendPix.get(40, 14), "Start of sweep must match source material");

                mindustry.ui.MindustrySBranding.blendDiagonalLightSweep(obsPix, glassPix, template, 0.5f, blendPix);
                assertEquals(0x444444ff, blendPix.get(40, 2), "Outline must stay rock-steady #444444 mid-sweep");

                mindustry.ui.MindustrySBranding.blendDiagonalLightSweep(obsPix, glassPix, template, 1f, blendPix);
                assertEquals(glassPix.get(40, 14), blendPix.get(40, 14), "End of sweep must match target material");
            }finally{
                obsPix.dispose();
                glassPix.dispose();
                blendPix.dispose();
            }

            // 5. Standalone sculpted S taskbar icon (both Planar and Depth forms) on transparent canvas
            var planarS = mindustry.ui.MindustrySBranding.renderEmblemPixmap(
                template, pal, "machined", "mt3", "engraved", 0.46f, true, false);
            var depthS = mindustry.ui.MindustrySBranding.renderEmblemPixmap(
                template, pal, "machined", "mt3", "engraved", 0.46f, false, false);
            var composedPlanar = mindustry.ui.MindustrySBranding.composeStandaloneIconPixmap(256, planarS);
            var composedDepth = mindustry.ui.MindustrySBranding.composeStandaloneIconPixmap(256, depthS);
            try{
                assertEquals(256, composedPlanar.width);
                assertEquals(256, composedPlanar.height);
                assertEquals(256, composedDepth.width);
                assertEquals(256, composedDepth.height);
                // Center bar of S (128, 128) must be solid opaque
                assertEquals(255, composedPlanar.get(128, 128) & 0xff);
                assertEquals(255, composedDepth.get(128, 128) & 0xff);
                // Outer corners (4, 4) and (250, 250) must stay transparent (no background box!)
                assertEquals(0, composedPlanar.get(4, 4) & 0xff);
                assertEquals(0, composedPlanar.get(250, 250) & 0xff);
                // Planar open upper-right slot (175, 82) must remain transparent!
                assertEquals(0, composedPlanar.get(175, 82) & 0xff,
                    "Standalone Planar S must keep its horizontal slot transparent");
            }finally{
                planarS.dispose();
                depthS.dispose();
                composedPlanar.dispose();
                composedDepth.dispose();
            }

            String cfg = mindustry.ui.MindustrySBranding.exportConfigString();
            assertTrue(cfg.contains("mat=rolling"));
            assertTrue(cfg.contains("iconMat=machined"));
            assertTrue(cfg.contains("outline=#444444"));
        }finally{
            template.dispose();
            bakedIcon.dispose();
        }
    }

    @Test
    void testPerformanceWave1AndWave2Optimizations(){
        // 1. TrackedSpriteBatch.isBlockBuildLayer matches exact Layer.blockBuilding and excludes ±0.001f drawRange wrappers
        assertTrue(TrackedSpriteBatch.isBlockBuildLayer(Layer.blockBuilding));
        assertFalse(TrackedSpriteBatch.isBlockBuildLayer(Layer.blockBuilding - 0.001f));
        assertFalse(TrackedSpriteBatch.isBlockBuildLayer(Layer.blockBuilding + 0.001f));
        assertFalse(TrackedSpriteBatch.isBlockBuildLayer(Layer.blockBuilding + 1f));

        // 2. BlockRenderer overscan hysteresis: panning inside overscan stays covered; leaving or extreme zoom-in invalidates
        assertTrue(BlockRenderer.isCoveredByOverscan(100f, 100f, 300f, 300f, 68f, 68f, 332f, 332f));
        assertFalse(BlockRenderer.isCoveredByOverscan(60f, 100f, 260f, 300f, 68f, 68f, 332f, 332f));
        assertFalse(BlockRenderer.isCoveredByOverscan(100f, 100f, 150f, 150f, 0f, 0f, 600f, 600f),
            "Extreme zoom-in must invalidate oversized overscan cache");

        // 3. MinimapRenderer 16x16 dirty-chunk origin math covers every tile cleanly across aligned, unaligned, and tiny maps
        int[][] mapDims = {{64, 64}, {20, 37}, {10, 10}, {257, 129}};
        for(int[] dim : mapDims){
            int mw = dim[0], mh = dim[1];
            int pxPerTile = 4;
            int chunkPx = MinimapRenderer.DIRTY_CHUNK_TILES * pxPerTile;
            int chunksX = Math.max(1, (mw + MinimapRenderer.DIRTY_CHUNK_TILES - 1) / MinimapRenderer.DIRTY_CHUNK_TILES);
            for(int ty = 0; ty < mh; ty += Math.max(1, mh / 5)){
                for(int tx = 0; tx < mw; tx += Math.max(1, mw / 5)){
                    int cIdx = MinimapRenderer.dirtyChunkIndex(tx, ty, chunksX);
                    int cx = cIdx % chunksX;
                    int cy = cIdx / chunksX;
                    int ox = MinimapRenderer.chunkUploadOriginX(cx, mw, pxPerTile);
                    int oy = MinimapRenderer.chunkUploadOriginY(cy, mh, pxPerTile);
                    int tilePx = tx * pxPerTile;
                    int tilePy = (mh - 1 - ty) * pxPerTile;
                    if(mw * pxPerTile >= chunkPx){
                        assertTrue(ox >= 0 && ox + chunkPx <= mw * pxPerTile, "Chunk X out of bounds");
                        assertTrue(tilePx >= ox && tilePx + pxPerTile <= ox + chunkPx, "Tile X not inside uploaded chunk");
                    }else{
                        assertEquals(0, ox);
                    }
                    if(mh * pxPerTile >= chunkPx){
                        assertTrue(oy >= 0 && oy + chunkPx <= mh * pxPerTile, "Chunk Y out of bounds");
                        assertTrue(tilePy >= oy && tilePy + pxPerTile <= oy + chunkPx, "Tile Y not inside uploaded chunk");
                    }else{
                        assertEquals(0, oy);
                    }
                }
            }
        }

        // 4. DamagePopupRenderer caches formatted popup text on add & updates on merge
        boolean prevHeadless = Vars.headless;
        boolean prevPopup = ForkQoL.damagePopup;
        float prevMin = ForkQoL.damagePopupMin;
        try{
            Vars.headless = false;
            ForkQoL.damagePopup = true;
            ForkQoL.damagePopupMin = 1f;
            DamagePopupRenderer.clear();
            DamagePopupRenderer.record(100f, 100f, 450f, false, Team.crux);
            DamagePopupRenderer.drainPending();
            assertEquals(1, DamagePopupRenderer.activeCount());
            assertEquals("-450", DamagePopupRenderer.activeText(0));

            DamagePopupRenderer.record(102f, 101f, 850f, false, Team.crux);
            DamagePopupRenderer.drainPending();
            assertEquals(1, DamagePopupRenderer.activeCount());
            assertEquals("-1.3k", DamagePopupRenderer.activeText(0));
        }finally{
            DamagePopupRenderer.clear();
            Vars.headless = prevHeadless;
            ForkQoL.damagePopup = prevPopup;
            ForkQoL.damagePopupMin = prevMin;
        }

        // 5. ParallelContext pooled SoundEntry buffers cleanly during parallel slice execution
        final int[] count = {0};
        mindustry.async.ParallelContext.forEachRange(400, 100, true, (slice, start, end) -> {
            mindustry.async.ParallelContext.playSound(mindustry.gen.Sounds.none, start, end);
            mindustry.async.ParallelContext.playSound(mindustry.gen.Sounds.none, start, end, 1f, 0.5f);
            synchronized(count){
                count[0]++;
            }
        });
        assertTrue(count[0] >= 1);

        // 7. Wave 3 DrawMulti safety guards: ImpactReactor/DrawPlasma/DrawBlurSpin/DrawWarmupRegion/DrawGlowRegion
        var impactMulti = new mindustry.world.draw.DrawMulti(
            new mindustry.world.draw.DrawRegion("-bottom"),
            new mindustry.world.draw.DrawPlasma(),
            new mindustry.world.draw.DrawDefault()
        );
        assertTrue(impactMulti.canUseBlockLayerInstancing(), "ImpactReactor DrawMulti must be instancing-eligible");

        var crafterMulti = new mindustry.world.draw.DrawMulti(
            new mindustry.world.draw.DrawDefault(),
            new mindustry.world.draw.DrawBlurSpin("-rotator", 6f),
            new mindustry.world.draw.DrawWarmupRegion(),
            new mindustry.world.draw.DrawGlowRegion()
        );
        assertTrue(crafterMulti.canUseBlockLayerInstancing(), "Standard blur-spin/warmup/glow DrawMulti must be instancing-eligible");

        var customLayerGlow = new mindustry.world.draw.DrawMulti(
            new mindustry.world.draw.DrawDefault(),
            new mindustry.world.draw.DrawGlowRegion(-1f)
        );
        assertFalse(customLayerGlow.canUseBlockLayerInstancing(), "Non-blockAdditive DrawGlowRegion must fall back safely");

        var liquidAfterPlasma = new mindustry.world.draw.DrawMulti(
            new mindustry.world.draw.DrawPlasma(),
            new mindustry.world.draw.DrawLiquidTile()
        );
        assertFalse(liquidAfterPlasma.canUseBlockLayerInstancing(), "DrawLiquidTile after DrawPlasma must fall back safely");

        // 6. DuctBuild sleeps when empty and wakes on handleStack; PowerGraph leaf removal preserves parent graph
        try{
            Vars.world.loadMap(Vars.maps.defaultMaps().first());
            Vars.state.set(mindustry.core.GameState.State.playing);
            Time.delta = 1f;
            mindustry.world.Tile ductTile = Vars.world.tile(8, 8);
            ductTile.setNet(Blocks.duct, Team.sharded, 0);
            var ductBuild = (mindustry.world.blocks.distribution.Duct.DuctBuild)ductTile.build;
            assertNotNull(ductBuild);
            assertTrue(ductBuild.isAdded());
            for(int t = 0; t < 70; t++){
                ductBuild.updateTile();
            }
            assertFalse(ductBuild.isAdded(), "Empty DuctBuild must go to sleep after timeToSleep");
            ductBuild.handleStack(Items.beryllium, 1, null);
            assertTrue(ductBuild.isAdded(), "handleStack must wake sleeping DuctBuild");

            // PowerGraph O(1) leaf removal: producer + node + leaf consumer
            mindustry.world.Tile genTile = Vars.world.tile(10, 10);
            mindustry.world.Tile nodeTile = Vars.world.tile(12, 10);
            mindustry.world.Tile leafTile = Vars.world.tile(14, 10);
            genTile.setNet(Blocks.solarPanel, Team.sharded, 0);
            nodeTile.setNet(Blocks.powerNode, Team.sharded, 0);
            leafTile.setNet(Blocks.arc, Team.sharded, 0);
            nodeTile.build.configure(genTile.pos());
            nodeTile.build.configure(leafTile.pos());

            mindustry.world.blocks.power.PowerGraph parentGraph = genTile.build.power.graph;
            assertSame(parentGraph, nodeTile.build.power.graph);
            assertSame(parentGraph, leafTile.build.power.graph);
            assertEquals(3, parentGraph.all.size);

            // Remove degree-1 leaf turret -> stays on same PowerGraph instance without BFS rebuild
            leafTile.build.powerGraphRemoved();
            assertSame(parentGraph, genTile.build.power.graph, "O(1) leaf removal must preserve remaining PowerGraph");
            assertSame(parentGraph, nodeTile.build.power.graph);
            assertEquals(2, parentGraph.all.size);
            assertNotSame(parentGraph, leafTile.build.power.graph);
        }finally{
            Time.delta = 1f;
            Vars.logic.reset();
            Vars.state.set(mindustry.core.GameState.State.menu);
        }
    }

    @Test
    void testEngineRefactorLazyBucketsParallelBarrierAndPhysics() throws Exception{
        // 1. InstancedSpriteBucket lazy allocation: 0 bytes allocated until first tryAdd, safe clear when unallocated
        var tex = new arc.graphics.Texture(){};
        var reg = new arc.graphics.g2d.TextureRegion(tex);
        var lazyBucket = new mindustry.graphics.InstancedSpriteBucket(64, 512, true);
        assertFalse(lazyBucket.isAllocated(), "Bucket must not allocate staging/native buffers before first use");
        assertEquals(64, lazyBucket.capacity());
        lazyBucket.clear();
        assertFalse(lazyBucket.isAllocated(), "Clearing empty bucket must keep it unallocated");
        assertTrue(lazyBucket.tryAdd(reg, 10f, 20f, 8f, 8f, 0f));
        assertTrue(lazyBucket.isAllocated(), "First tryAdd must lazily allocate buffers");
        assertEquals(1, lazyBucket.count());
        lazyBucket.clear();
        assertEquals(0, lazyBucket.count());

        // 2. ParallelContext reusable barrier: exact coverage across odd sizes + deterministic slice flush + error recovery
        int[] sizes = {1, 7, 100, 1001, 4099};
        for(int n : sizes){
            int[] hits = new int[n];
            var order = new arc.struct.IntSeq();
            mindustry.async.ParallelContext.forEachRange(n, 16, true, (slice, start, end) -> {
                for(int i = start; i < end; i++){
                    hits[i]++;
                }
                final int s = slice;
                mindustry.async.ParallelContext.defer(() -> order.add(s));
            });
            for(int i = 0; i < n; i++){
                assertEquals(1, hits[i], "Index " + i + " hit count mismatch for n=" + n);
            }
            for(int i = 1; i < order.size; i++){
                assertTrue(order.get(i) >= order.get(i - 1), "Deferred flush must preserve deterministic slice order");
            }
        }

        // Exception inside parallel task must propagate and leave pool unlocked for next call
        assertThrows(IllegalStateException.class, () ->
            mindustry.async.ParallelContext.forEachRange(500, 32, false, (slice, start, end) -> {
                if(slice == 1) throw new IllegalStateException("expected-test-boom");
            })
        );
        int[] afterBoom = new int[200];
        mindustry.async.ParallelContext.runTasks(200, false, i -> afterBoom[i] = 1);
        for(int v : afterBoom) assertEquals(1, v);

        // Concurrent caller stress (simulates AvoidanceProcess + Logic.update calling ParallelContext simultaneously)
        java.util.concurrent.atomic.AtomicBoolean bgFailed = new java.util.concurrent.atomic.AtomicBoolean(false);
        Thread bg = new Thread(() -> {
            try{
                for(int iter = 0; iter < 80; iter++){
                    int[] arr = new int[256];
                    mindustry.async.ParallelContext.forEachRange(256, 16, (s, e) -> {
                        for(int i = s; i < e; i++) arr[i]++;
                    });
                    for(int v : arr){
                        if(v != 1){
                            bgFailed.set(true);
                            return;
                        }
                    }
                }
            }catch(Throwable t){
                bgFailed.set(true);
            }
        });
        bg.start();
        for(int iter = 0; iter < 80; iter++){
            int[] arr = new int[512];
            mindustry.async.ParallelContext.forEachRange(512, 32, true, (slice, s, e) -> {
                for(int i = s; i < e; i++) arr[i]++;
            });
            for(int v : arr) assertEquals(1, v);
        }
        bg.join(10_000);
        assertFalse(bg.isAlive(), "Concurrent ParallelContext caller must never deadlock");
        assertFalse(bgFailed.get(), "Concurrent ParallelContext caller must see exact 1x coverage");

        // 3. PhysicsProcess deadlock-free parallel slicing (> 256 bodies in one layer) + clean reset
        try{
            Vars.world.loadMap(Vars.maps.defaultMaps().first());
            Vars.state.set(mindustry.core.GameState.State.playing);
            Vars.unitPhysics.init();
            for(int i = 0; i < 280; i++){
                mindustry.gen.Unit u = mindustry.content.UnitTypes.dagger.spawn(Team.sharded, 120f + (i % 16) * 4f, 120f + (i / 16) * 4f);
                assertNotNull(u);
            }
            for(int step = 0; step < 5; step++){
                Vars.unitPhysics.begin();
            }
            Vars.unitPhysics.reset();
            for(mindustry.gen.Unit u : mindustry.gen.Groups.unit){
                assertFalse(Float.isNaN(u.x) || Float.isNaN(u.y), "Physics positions must stay finite");
            }
        }finally{
            Vars.logic.reset();
            Vars.state.set(mindustry.core.GameState.State.menu);
        }
    }

    @Test
    void testClientLauncherFpsCapResolution(){
        // Focused in-game respects configured FPS cap (including unlimited > 240 -> 0)
        assertEquals(0, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, false, false));
        assertEquals(144, mindustry.ClientLauncher.resolveEffectiveFpsCap(144, false, false));
        assertEquals(60, mindustry.ClientLauncher.resolveEffectiveFpsCap(60, false, false));

        // Main menu caps FPS to monitor max refresh rate (or lower user cap) while supporting >240Hz monitors
        assertEquals(mindustry.ClientLauncher.menuUnlimitedCapFps, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, true, false));
        assertEquals(165, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, true, false, 165));
        assertEquals(360, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, true, false, 360));
        assertEquals(60, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, true, false, 60));
        assertEquals(60, mindustry.ClientLauncher.resolveEffectiveFpsCap(144, true, false, 60));
        assertEquals(60, mindustry.ClientLauncher.resolveEffectiveFpsCap(60, true, false, 165));
        assertEquals(mindustry.ClientLauncher.menuUnlimitedCapFps, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, true, false, 0));

        // Background/unfocused does NOT throttle to 30 FPS (preserves full configured / menu cap)
        assertEquals(0, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, false, true));
        assertEquals(mindustry.ClientLauncher.menuUnlimitedCapFps, mindustry.ClientLauncher.resolveEffectiveFpsCap(245, true, true));
        assertEquals(144, mindustry.ClientLauncher.resolveEffectiveFpsCap(144, false, true));
        assertEquals(15, mindustry.ClientLauncher.resolveEffectiveFpsCap(15, false, true));
    }

    @Test
    void testLightRendererLightsSeqIsTypedRunnableArray() throws Exception{
        java.nio.file.Path lightPath = java.nio.file.Path.of("../src/mindustry/graphics/LightRenderer.java");
        if(!java.nio.file.Files.exists(lightPath)) lightPath = java.nio.file.Path.of("../core/src/mindustry/graphics/LightRenderer.java");
        java.nio.file.Path fogPath = lightPath.resolveSibling("FogRenderer.java");

        String lightSrc = java.nio.file.Files.readString(lightPath);
        assertTrue(lightSrc.contains("new Seq<>(Runnable.class)"), "LightRenderer.lights must use Runnable.class backing array");
        String fogSrc = java.nio.file.Files.readString(fogPath);
        assertFalse(fogSrc.contains("Unit[] uItems = units.items"), "FogRenderer must not cast untyped team.data().units.items to Unit[]");
    }

    @Test
    void testMindustrySLocalizationBundlesComplete() throws Exception{
        java.nio.file.Path enPath = java.nio.file.Path.of("bundles/bundle.properties");
        if(!java.nio.file.Files.exists(enPath)) enPath = java.nio.file.Path.of("../core/assets/bundles/bundle.properties");
        java.nio.file.Path zhPath = enPath.resolveSibling("bundle_zh_CN.properties");
        java.nio.file.Path ruPath = enPath.resolveSibling("bundle_ru.properties");

        var en = new java.util.Properties();
        var zh = new java.util.Properties();
        var ru = new java.util.Properties();
        try(var r = java.nio.file.Files.newBufferedReader(enPath, java.nio.charset.StandardCharsets.UTF_8)){ en.load(r); }
        try(var r = java.nio.file.Files.newBufferedReader(zhPath, java.nio.charset.StandardCharsets.UTF_8)){ zh.load(r); }
        try(var r = java.nio.file.Files.newBufferedReader(ruPath, java.nio.charset.StandardCharsets.UTF_8)){ ru.load(r); }

        String[] requiredKeys = {
            "setting.multicore.name", "setting.gpuinstancing.name", "setting.effectdedupmode.name",
            "effectdedup.preparing", "effectdedup.ready", "effectdedup.emergency",
            "rules.allowcampaignblocks", "rules.allowcampaignblocks.info", "keybind.range_viewer.name",
            "landingpad.infinitesupply",
            "setting.qol.section.performance", "setting.qol.section.camera", "setting.qol.section.overlays",
            "setting.qol.section.combatlogic", "setting.qol.section.hud", "setting.qol.section.snapshots",
            "setting.qol.section.chattranslate", "setting.qol.section.iconstudio",
            "setting.qol.minimapquality.vanilla", "setting.qol.minimapquality.blockcolors", "setting.qol.minimapquality.sprites",
            "setting.effectdedupmode.off", "setting.effectdedupmode.conservative", "setting.effectdedupmode.balanced",
            "setting.effectdedupmode.aggressive", "setting.effectdedupmode.dynamic",
            "setting.qol.reset", "setting.qol.reset.done",
            "iconstudio.preview.rolling", "iconstudio.preview.static", "iconstudio.copy", "iconstudio.reset",
            "iconstudio.material", "iconstudio.presets", "iconstudio.generate", "iconstudio.wires",
            "iconstudio.taskbar", "iconstudio.form.planar", "iconstudio.form.depth", "iconstudio.icon.default"
        };
        for(String k : requiredKeys){
            assertNotNull(en.getProperty(k), "Missing key in bundle.properties: " + k);
            assertFalse(en.getProperty(k).trim().isEmpty(), "Empty value in bundle.properties: " + k);
            assertNotNull(zh.getProperty(k), "Missing key in bundle_zh_CN.properties: " + k);
            assertFalse(zh.getProperty(k).trim().isEmpty(), "Empty value in bundle_zh_CN.properties: " + k);
            assertNotNull(ru.getProperty(k), "Missing key in bundle_ru.properties: " + k);
            assertFalse(ru.getProperty(k).trim().isEmpty(), "Empty value in bundle_ru.properties: " + k);
        }
        // Ensure zero missing keys in bundle_ru.properties and bundle_zh_CN.properties across all EN bundle keys
        for(String k : en.stringPropertyNames()){
            assertNotNull(zh.getProperty(k), "Missing key in bundle_zh_CN.properties: " + k);
            assertNotNull(ru.getProperty(k), "Missing key in bundle_ru.properties: " + k);
            if(k.startsWith("iconstudio.") || k.startsWith("sidebar.") || k.startsWith("watcher.")
                || k.startsWith("snapshots.") || k.startsWith("audiobalancer.") || k.startsWith("rangeviewer.")
                || k.startsWith("setting.qol.") || k.startsWith("effectdedup.") || k.startsWith("hud.wave.")
                || k.startsWith("keybind.") || k.equals("category.fork_qol.name")){
                assertFalse(zh.getProperty(k).trim().isEmpty(), "Empty MindustryS key in bundle_zh_CN.properties: " + k);
                assertFalse(ru.getProperty(k).trim().isEmpty(), "Empty MindustryS key in bundle_ru.properties: " + k);
            }
        }
    }

    @Test
    void testSidebarScrollSettlesWithoutRollWhileClosed() throws Exception{
        // 1. Verify Arc ScrollPane behavior: setScrollPercentY(1f) alone leaves visualScrollY lagging,
        //    whereas setScrollPercentY(1f) + updateVisualScroll() snaps both to maxY with zero residual roll.
        arc.scene.ui.layout.Table content = new arc.scene.ui.layout.Table();
        for(int i = 0; i < 30; i++){
            content.add(new arc.scene.Element()).size(260f, 30f).row();
        }
        arc.scene.ui.ScrollPane pane = new arc.scene.ui.ScrollPane(content, new arc.scene.ui.ScrollPane.ScrollPaneStyle());
        pane.setSize(280f, 200f);
        pane.layout();
        assertTrue(pane.getMaxY() > 400f, "Overflow ScrollPane must have positive maxY");

        // Smooth scroll while hidden leaves visualScrollY behind (would visibly roll when drawer becomes visible)
        pane.setScrollPercentY(1f);
        assertEquals(pane.getMaxY(), pane.getScrollY(), 0.01f);
        assertEquals(0f, pane.getVisualScrollY(), 0.01f, "Without updateVisualScroll, visualScrollY stays at 0");

        // Instant snap settles visualScrollY immediately
        pane.updateVisualScroll();
        assertEquals(pane.getMaxY(), pane.getVisualScrollY(), 0.01f, "updateVisualScroll must snap visualScrollY to maxY");

        // 2. Bar.snap() must safely handle null fraction and settle value/blink immediately
        mindustry.ui.Bar emptyBar = new mindustry.ui.Bar();
        emptyBar.snap();
        final float[] frac = {1f};
        mindustry.ui.Bar liveBar = new mindustry.ui.Bar("HP", arc.graphics.Color.green, () -> frac[0]);
        liveBar.flash();
        frac[0] = 0.25f;
        liveBar.snap();
        java.lang.reflect.Field valField = mindustry.ui.Bar.class.getDeclaredField("value");
        java.lang.reflect.Field blinkField = mindustry.ui.Bar.class.getDeclaredField("blink");
        valField.setAccessible(true);
        blinkField.setAccessible(true);
        assertEquals(0.25f, valField.getFloat(liveBar), 1e-4f, "Bar.snap() must update value to current fraction");
        assertEquals(0f, blinkField.getFloat(liveBar), 1e-4f, "Bar.snap() must clear stale damage blink");

        // 3. Verify ChatPanel, ConsolePanel, SnapshotsPanel, and LeftSidebarFragment settle while closed & on reveal
        java.nio.file.Path leftPath = java.nio.file.Path.of("../src/mindustry/ui/fragments/LeftSidebarFragment.java");
        if(!java.nio.file.Files.exists(leftPath)) leftPath = java.nio.file.Path.of("../core/src/mindustry/ui/fragments/LeftSidebarFragment.java");
        if(!java.nio.file.Files.exists(leftPath)) leftPath = java.nio.file.Path.of("core/src/mindustry/ui/fragments/LeftSidebarFragment.java");
        java.nio.file.Path sidebarDir = leftPath.getParent().getParent().resolve("sidebar");

        String leftSrc = java.nio.file.Files.readString(leftPath).replace("\r\n", "\n");
        assertTrue(leftSrc.contains("private void scrollToBottomInstant(") && leftSrc.contains("pane.updateVisualScroll();"),
            "LeftSidebarFragment must provide scrollToBottomInstant with updateVisualScroll()");
        assertTrue(leftSrc.contains("prepareActiveTabForReveal();"),
            "LeftSidebarFragment must settle active tab synchronously when drawer reveals or tab switches");
        assertFalse(leftSrc.contains("if(nowReady && !wasReady){\n            if(activeTab == TabId.chat && chatPanel != null && chatPanel.autoScroll()){\n                chatPanel.scheduleScrollBottom();"),
            "Opening animation ready check must snap instead of scheduling a delayed smooth roll");
        assertTrue(leftSrc.contains("consolePanel.sync(vis);"),
            "ConsolePanel must sync while closed via its built-in SidebarTool onUpdate so output settles before open");

        String chatSrc = java.nio.file.Files.readString(sidebarDir.resolve("ChatPanel.java")).replace("\r\n", "\n");
        assertTrue(chatSrc.contains("if(result.fullRebuild || !chatTabVisible){\n                snapScrollBottom();"),
            "ChatPanel must snap scroll immediately when syncing while closed or on another tab");

        String consoleSrc = java.nio.file.Files.readString(sidebarDir.resolve("ConsolePanel.java")).replace("\r\n", "\n");
        assertTrue(consoleSrc.contains("public void sync(boolean consoleTabVisible)") && consoleSrc.contains("snapScrollBottom();"),
            "ConsolePanel must snap scroll immediately while hidden");

        String snapSrc = java.nio.file.Files.readString(sidebarDir.resolve("SnapshotsPanel.java")).replace("\r\n", "\n");
        assertTrue(snapSrc.contains("public void sync(boolean snapshotsTabVisible)") && snapSrc.contains("host.scrollToBottomInstant(scroll);"),
            "SnapshotsPanel must sync and snap scroll immediately while hidden");
    }

    @Test
    void testRangeViewerCombinedUnionArcs(){
        // 1. Single circle -> 1 full circle arc
        Seq<mindustry.graphics.RangeViewerOverlay.UnionArc> single =
            mindustry.graphics.RangeViewerOverlay.computeUnionArcs(new float[]{10f, 20f, 100f}, 1);
        assertEquals(1, single.size);
        assertTrue(single.first().isFullCircle());

        // 2. Two disjoint circles -> 2 full circle arcs
        Seq<mindustry.graphics.RangeViewerOverlay.UnionArc> disjoint =
            mindustry.graphics.RangeViewerOverlay.computeUnionArcs(new float[]{0f, 0f, 50f, 200f, 0f, 50f}, 2);
        assertEquals(2, disjoint.size);
        assertTrue(disjoint.get(0).isFullCircle() && disjoint.get(1).isFullCircle());

        // 3. Two overlapping equal circles at distance R -> each loses 120 deg (2pi/3), leaving 240 deg (4pi/3) stitched
        float r = 100f;
        Seq<mindustry.graphics.RangeViewerOverlay.UnionArc> overlap =
            mindustry.graphics.RangeViewerOverlay.computeUnionArcs(new float[]{0f, 0f, r, r, 0f, r}, 2);
        assertEquals(2, overlap.size, "Overlapping pair must stitch across 0/2pi seam into exactly 2 continuous arcs");
        float expectedSpan = arc.math.Mathf.PI2 * (2f / 3f);
        assertEquals(expectedSpan, overlap.get(0).endRad - overlap.get(0).startRad, 0.01f);
        assertEquals(expectedSpan, overlap.get(1).endRad - overlap.get(1).startRad, 0.01f);

        // 4. Strictly contained circle is completely pruned
        Seq<mindustry.graphics.RangeViewerOverlay.UnionArc> contained =
            mindustry.graphics.RangeViewerOverlay.computeUnionArcs(new float[]{0f, 0f, 120f, 15f, 10f, 40f}, 2);
        assertEquals(1, contained.size);
        assertEquals(120f, contained.first().radius, 0.01f);
        assertTrue(contained.first().isFullCircle());

        // 5. Two identical stacked circles must emit 1 outer boundary (not 0 or 2)
        Seq<mindustry.graphics.RangeViewerOverlay.UnionArc> stacked =
            mindustry.graphics.RangeViewerOverlay.computeUnionArcs(new float[]{50f, 50f, 80f, 50f, 50f, 80f}, 2);
        assertEquals(1, stacked.size);
        assertTrue(stacked.first().isFullCircle());

        // 6. 3-circle cluster: every point on every emitted outer arc must not lie strictly inside any other circle
        float[] cluster = {0f, 0f, 100f, 70f, 0f, 100f, 35f, 60f, 90f};
        Seq<mindustry.graphics.RangeViewerOverlay.UnionArc> arcs =
            mindustry.graphics.RangeViewerOverlay.computeUnionArcs(cluster, 3);
        assertTrue(arcs.size >= 3);
        for(var a : arcs){
            for(int s = 1; s <= 7; s++){
                float ang = a.startRad + (a.endRad - a.startRad) * (s / 8f);
                float px = a.cx + arc.math.Mathf.cos(ang) * a.radius;
                float py = a.cy + arc.math.Mathf.sin(ang) * a.radius;
                for(int c = 0; c < 3; c++){
                    float cx = cluster[c * 3], cy = cluster[c * 3 + 1], cr = cluster[c * 3 + 2];
                    float dist = arc.math.Mathf.dst(px, py, cx, cy);
                    assertTrue(dist >= cr - 0.1f, "Outer union arc point must never fall strictly inside another circle");
                }
            }
        }
    }

    @Test
    void testSmartSafeBridgeAutoLink(){
        var itemBridge = (mindustry.world.blocks.distribution.ItemBridge)Blocks.itemBridge;
        var liquidBridge = (mindustry.world.blocks.distribution.ItemBridge)Blocks.bridgeConduit;
        try{
            mindustry.world.blocks.distribution.ItemBridge.resetAutoLinkState();

            // 1. Pure decision table
            assertTrue(mindustry.world.blocks.distribution.ItemBridge.shouldAutoLink(false, null, -1));
            assertFalse(mindustry.world.blocks.distribution.ItemBridge.shouldAutoLink(true, null, -1));
            assertFalse(mindustry.world.blocks.distribution.ItemBridge.shouldAutoLink(false, new arc.math.geom.Point2(2, 0), -1));
            assertFalse(mindustry.world.blocks.distribution.ItemBridge.shouldAutoLink(false, null, arc.math.geom.Point2.pack(5, 5)));

            // Setup test world
            mindustry.world.Tiles tiles = Vars.world.resize(24, 24);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 24; x++){
                for(int y = 0; y < 24; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            // 2. Manual 3-click chain still auto-links: (4,4) -> (7,4) -> (10,4)
            Vars.world.tile(4, 4).setBlock(Blocks.itemBridge, Team.sharded);
            var b1 = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(4, 4).build;
            b1.playerPlaced(null);
            assertSame(b1, itemBridge.lastBuild);

            Vars.world.tile(7, 4).setBlock(Blocks.itemBridge, Team.sharded);
            var b2 = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(7, 4).build;
            b2.playerPlaced(null);
            assertEquals(b2.pos(), b1.link, "Manual click 2 must auto-link from click 1");
            assertEquals(-1, b2.link);
            assertSame(b2, itemBridge.lastBuild);

            Vars.world.tile(10, 4).setBlock(Blocks.itemBridge, Team.sharded);
            var b3 = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(10, 4).build;
            b3.playerPlaced(null);
            assertEquals(b3.pos(), b2.link, "Manual click 3 must auto-link from click 2");
            assertSame(b3, itemBridge.lastBuild);

            // 3. Clearing lastBuild (deselect / block switch) breaks the chain cleanly across all subclasses
            Vars.world.tile(4, 14).setBlock(Blocks.bridgeConduit, Team.sharded);
            var lb1 = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(4, 14).build;
            lb1.playerPlaced(null);
            assertSame(lb1, liquidBridge.lastBuild);

            mindustry.world.blocks.distribution.ItemBridge.clearAllLastBuilds();
            assertNull(itemBridge.lastBuild);
            assertNull(liquidBridge.lastBuild);

            Vars.world.tile(13, 4).setBlock(Blocks.itemBridge, Team.sharded);
            var b4 = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(13, 4).build;
            b4.playerPlaced(null);
            assertEquals(-1, b3.link, "Cleared anchor must not hijack next manual bridge");
            assertSame(b4, itemBridge.lastBuild);

            // 4. Suppressed schematic / rebuild / drag-line bridges do not hijack or arm lastBuild
            int schemA = arc.math.geom.Point2.pack(13, 7);
            int schemB = arc.math.geom.Point2.pack(16, 7);
            mindustry.world.blocks.distribution.ItemBridge.suppressAutoLink(schemA);
            mindustry.world.blocks.distribution.ItemBridge.suppressAutoLink(schemB);

            Vars.world.tile(13, 7).setBlock(Blocks.itemBridge, Team.sharded);
            var sa = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(13, 7).build;
            sa.playerPlaced(null);
            assertEquals(-1, b4.link, "Suppressed bridge must not hijack armed lastBuild");
            assertSame(b4, itemBridge.lastBuild, "Suppressed bridge must not overwrite lastBuild");

            Vars.world.tile(16, 7).setBlock(Blocks.itemBridge, Team.sharded);
            var sb = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(16, 7).build;
            sb.playerPlaced(null);
            assertEquals(-1, sa.link, "Suppressed schematic bridges must not auto-link to each other");
            assertEquals(-1, sb.link);

            // 5. Explicit schematic/rebuild config (even unlinked exit config) never hijacks or arms lastBuild
            Vars.world.tile(13, 1).setBlock(Blocks.itemBridge, Team.sharded);
            var rebuiltExit = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(13, 1).build;
            var exitCfg = rebuiltExit.config(); // Point2(-1 - x, -1 - y), non-null even when link == -1
            rebuiltExit.configured(null, exitCfg);
            rebuiltExit.playerPlaced(exitCfg);
            assertEquals(-1, b4.link, "Rebuilt exit bridge with explicit config must not hijack lastBuild");
            assertEquals(-1, rebuiltExit.link);
            assertSame(b4, itemBridge.lastBuild);

            // 6. allowAutoLink clears stale suppression when user manually places on that tile
            int stalePos = arc.math.geom.Point2.pack(16, 4);
            mindustry.world.blocks.distribution.ItemBridge.suppressAutoLink(stalePos);
            mindustry.world.blocks.distribution.ItemBridge.allowAutoLink(stalePos);
            Vars.world.tile(16, 4).setBlock(Blocks.itemBridge, Team.sharded);
            var b5 = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(16, 4).build;
            b5.playerPlaced(null);
            assertEquals(b5.pos(), b4.link, "Manual placement after allowAutoLink must still connect");

            // 7. Destroyed & replaced lastBuild must not be matched by findLink
            Vars.world.tile(16, 4).setAir();
            Vars.world.tile(16, 4).setBlock(Blocks.itemBridge, Team.sharded);
            assertNull(itemBridge.findLink(19, 4), "findLink must ignore stale destroyed lastBuild");
        }finally{
            mindustry.world.blocks.distribution.ItemBridge.resetAutoLinkState();
        }
    }

    @Test
    void testPressReleaseBuildingConfig(){
        boolean prevSetting = ForkQoL.pressReleaseConfig;
        try{
            ForkQoL.pressReleaseConfig = true;

            mindustry.world.Tiles tiles = Vars.world.resize(24, 24);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 24; x++){
                for(int y = 0; y < 24; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            var frag = new mindustry.ui.fragments.BlockConfigFragment();
            var root = new arc.scene.ui.layout.WidgetGroup();
            frag.build(root);

            var selectedField = mindustry.ui.fragments.BlockConfigFragment.class.getDeclaredField("selected");
            selectedField.setAccessible(true);
            var tableField = mindustry.ui.fragments.BlockConfigFragment.class.getDeclaredField("table");
            tableField.setAccessible(true);
            var popupTable = (arc.scene.ui.layout.Table)tableField.get(frag);

            // Place test buildings
            Vars.world.tile(4, 4).setBlock(Blocks.itemBridge, Team.sharded);
            Vars.world.tile(7, 4).setBlock(Blocks.itemBridge, Team.sharded);
            Vars.world.tile(4, 10).setBlock(Blocks.powerNode, Team.sharded);
            Vars.world.tile(7, 10).setBlock(Blocks.battery, Team.sharded);
            Vars.world.tile(12, 10).setBlock(Blocks.microProcessor, Team.sharded);
            Vars.world.tile(15, 10).setBlock(Blocks.vault, Team.sharded);
            Vars.world.tile(12, 4).setBlock(Blocks.sorter, Team.sharded);

            var bridgeA = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(4, 4).build;
            var bridgeB = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.tile(7, 4).build;
            var node = (mindustry.world.blocks.power.PowerNode.PowerNodeBuild)Vars.world.tile(4, 10).build;
            var battery = Vars.world.tile(7, 10).build;
            var proc = (mindustry.world.blocks.logic.LogicBlock.LogicBuild)Vars.world.tile(12, 10).build;
            var vault = Vars.world.tile(15, 10).build;
            var sorter = Vars.world.tile(12, 4).build;

            // 1. Bridge quick click (release on same building) -> stays open, no link
            frag.showConfig(bridgeA);
            frag.beginPressRelease(bridgeA, 100f, 100f);
            assertTrue(frag.isPressReleaseActive());
            assertFalse(frag.finishPressRelease(101f, 101f, bridgeA.x, bridgeA.y, bridgeA));
            assertTrue(frag.isShown(), "Quick click on same building must keep config open");
            assertEquals(-1, bridgeA.link);

            // 2. Bridge press-drag-release onto valid target B -> links A -> B and closes immediately
            frag.beginPressRelease(bridgeA, 100f, 100f);
            assertTrue(frag.finishPressRelease(160f, 100f, bridgeB.x, bridgeB.y, bridgeB));
            assertEquals(bridgeB.pos(), bridgeA.link, "Press-drag-release must link Bridge A -> B");
            assertFalse(frag.isShown(), "Press-drag-release link must close selection immediately");

            // 3. Bridge reverse press-drag-release B -> A -> reverses link and closes immediately
            frag.showConfig(bridgeB);
            frag.beginPressRelease(bridgeB, 160f, 100f);
            assertTrue(frag.finishPressRelease(100f, 100f, bridgeA.x, bridgeA.y, bridgeA));
            assertEquals(bridgeA.pos(), bridgeB.link, "Press-drag-release onto incoming bridge must reverse link");
            assertEquals(-1, bridgeA.link);
            assertFalse(frag.isShown());

            // 4. Micro-jitter (< 5px) onto empty ground -> treated as quick click, stays open
            frag.showConfig(bridgeA);
            frag.beginPressRelease(bridgeA, 100f, 100f);
            assertFalse(frag.finishPressRelease(102f, 101f, 0f, 0f, null));
            assertTrue(frag.isShown(), "Sub-threshold micro-jitter must stay open like quick click");

            // 5. Intentional drag (>= 5px) onto empty ground -> cancels and closes
            frag.beginPressRelease(bridgeA, 100f, 100f);
            assertTrue(frag.finishPressRelease(140f, 100f, 0f, 0f, null));
            assertFalse(frag.isShown(), "Dragging off onto empty ground must close config");

            // 6. Power Node: quick click stays open without auto-linking; drag-release onto battery links and closes
            frag.showConfig(node);
            frag.beginPressRelease(node, 200f, 200f);
            assertFalse(frag.finishPressRelease(200f, 200f, node.x, node.y, node));
            assertTrue(frag.isShown());
            assertEquals(0, node.power.links.size, "Quick click on Power Node must not trigger double-tap auto-link");

            frag.beginPressRelease(node, 200f, 200f);
            assertTrue(frag.finishPressRelease(260f, 200f, battery.x, battery.y, battery));
            assertTrue(node.power.links.contains(battery.pos()), "Press-drag-release must link Power Node -> Battery");
            assertFalse(frag.isShown());

            // 7. Logic Processor: press-drag-release onto Vault links it and closes
            selectedField.set(frag, proc);
            popupTable.clearChildren();
            popupTable.visible = true;
            frag.beginPressRelease(proc, 300f, 300f);
            assertTrue(frag.finishPressRelease(360f, 300f, vault.x, vault.y, vault));
            assertTrue(proc.links.contains(l -> l.x == vault.tileX() && l.y == vault.tileY() && l.valid),
                "Press-drag-release must link Logic Processor -> Vault");
            assertFalse(frag.isShown());

            // 8. Popup button hit: releasing over an enabled popup Button fires click & closes;
            //    releasing over non-button popup padding keeps open;
            //    releasing over an unrelated building cancels without opening it.
            boolean[] buttonFired = {false};
            selectedField.set(frag, sorter);
            popupTable.clearChildren();
            popupTable.visible = true;
            popupTable.setBounds(400f, 400f, 120f, 60f);
            popupTable.setScale(1f, 1f);
            var btn = new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle());
            btn.clicked(() -> buttonFired[0] = true);
            var padElem = new arc.scene.Element();
            popupTable.add(btn).size(60f, 60f);
            popupTable.add(padElem).size(60f, 60f);
            popupTable.layout();

            // Releasing on non-button popup area keeps popup open; hover target lookup ignores padding
            assertSame(btn, frag.findHoveredMenuTarget(430f, 430f), "Hovering enabled popup button must resolve for select box");
            assertNull(frag.findHoveredMenuTarget(490f, 430f), "Hovering non-button padding must not show select box");
            frag.beginPressRelease(sorter, 380f, 380f);
            assertTrue(frag.finishPressRelease(490f, 430f, sorter.x, sorter.y, sorter));
            assertTrue(frag.isShown(), "Releasing on non-button popup area must keep popup open");
            assertFalse(buttonFired[0]);

            // Releasing on Button triggers click and closes popup (even if scaleX is mid-animation)
            popupTable.scaleX = 0.25f;
            frag.beginPressRelease(sorter, 380f, 380f);
            assertTrue(frag.finishPressRelease(430f, 430f, sorter.x, sorter.y, sorter));
            assertTrue(buttonFired[0], "Releasing on popup Button must fire its click action");
            assertFalse(frag.isShown(), "Releasing on popup Button must close popup");

            // Dragging off Sorter onto unrelated Vault cancels without opening Vault
            selectedField.set(frag, sorter);
            popupTable.clearChildren();
            popupTable.visible = true;
            frag.beginPressRelease(sorter, 380f, 380f);
            assertTrue(frag.finishPressRelease(450f, 380f, vault.x, vault.y, vault));
            assertFalse(frag.isShown(), "Dragging off Sorter onto unrelated building must cancel cleanly");

            // 9. Link aid classification (possible targets only: none / link / unlink)
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.none,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(sorter, vault));
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.none,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(bridgeB, bridgeB));
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.none,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(bridgeB, null),
                "Open space must show no aid line");
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.none,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(bridgeB, vault),
                "Invalid target must show no aid line");
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.unlink,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(bridgeB, bridgeA),
                "Hovering an already-linked bridge must preview unlink");
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.link,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(bridgeA, bridgeB),
                "Hovering an incoming bridge must preview the reversed link");
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.unlink,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(node, battery),
                "Hovering an already-linked power target must preview unlink");
            assertEquals(mindustry.ui.fragments.BlockConfigFragment.LinkPreviewKind.unlink,
                mindustry.ui.fragments.BlockConfigFragment.classifyPressReleaseTarget(proc, vault),
                "Hovering an already-linked logic target must preview unlink");

            // 10. Setting off disables press-and-release
            ForkQoL.pressReleaseConfig = false;
            frag.showConfig(bridgeA);
            frag.beginPressRelease(bridgeA, 100f, 100f);
            assertFalse(frag.isPressReleaseActive(), "Disabling setting must prevent press-and-release activation");
        }catch(Exception e){
            throw new RuntimeException(e);
        }finally{
            ForkQoL.pressReleaseConfig = prevSetting;
        }
    }

    @Test
    void testSorterFamilyTracksItemFlux(){
        var prevState = Vars.state.getState();
        float prevDelta = arc.util.Time.delta;
        float prevTime = arc.util.Time.time;
        var fragment = new mindustry.ui.fragments.PlacementFragment();
        try{
            Vars.state.set(GameState.State.playing);

            mindustry.world.Tiles tiles = Vars.world.resize(20, 12);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 20; x++){
                for(int y = 0; y < 12; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            mindustry.world.Block[] family = {
                Blocks.sorter,
                Blocks.invertedSorter,
                Blocks.overflowGate,
                Blocks.underflowGate,
                Blocks.junction
            };

            arc.util.Time.delta = 1f;
            for(int i = 0; i < family.length; i++){
                int x = 2 + i * 3;
                int y = 5;
                // Place a source conveyor to the left, the block at (x, y), and an itemVoid to the right & above/below
                Vars.world.tile(x - 1, y).setBlock(Blocks.conveyor, Team.sharded, 0);
                Vars.world.tile(x, y).setBlock(family[i], Team.sharded);
                Vars.world.tile(x + 1, y).setBlock(Blocks.itemVoid, Team.sharded);
                Vars.world.tile(x, y + 1).setBlock(Blocks.itemVoid, Team.sharded);
                Vars.world.tile(x, y - 1).setBlock(Blocks.itemVoid, Team.sharded);

                var src = Vars.world.tile(x - 1, y).build;
                var target = Vars.world.tile(x, y).build;
                assertNotNull(target.flowItems(), family[i].name + " must expose flowItems()");

                // Hover target and push items through it
                for(int t = 0; t < 45; t++){
                    arc.util.Time.time += 1f;
                    fragment.updateFlowTracking(target);
                    if(target.acceptItem(src, Items.copper)){
                        target.handleItem(src, Items.copper);
                    }
                    if(target instanceof mindustry.world.blocks.distribution.Junction.JunctionBuild){
                        target.updateTile();
                    }
                }

                assertTrue(target.flowItems().getTotalFlowRate() > 0f,
                    family[i].name + " must report positive total flux when items pass through");
                assertTrue(target.flowItems().getFlowRate(Items.copper) > 0f,
                    family[i].name + " must report positive copper flux");

                // Unhover resets cleanly
                fragment.updateFlowTracking(null);
                assertTrue(target.flowItems().getTotalFlowRate() < 0f,
                    family[i].name + " flux must stop cleanly when unhovered");
            }
        }finally{
            fragment.updateFlowTracking(null);
            arc.util.Time.delta = prevDelta;
            arc.util.Time.time = prevTime;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testSidebarToolApiRegistryOrderIsolationAndConsoleFallback(){
        boolean prevLeftSidebar = ForkQoL.leftSidebar;
        try{
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
            ForkQoL.leftSidebar = true;

            // Register core + optional built-in tools mimicking LeftSidebarFragment
            var chat = new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_CHAT).title("Chat").order(10);
            chat.builtIn = true;
            chat.core = true;
            mindustry.ui.sidebar.SidebarTools.register(chat);

            var alerts = new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_ALERTS).title("Watcher").order(20);
            alerts.builtIn = true;
            alerts.core = true;
            mindustry.ui.sidebar.SidebarTools.register(alerts);

            var console = new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_CONSOLE).title("Console").order(30);
            console.builtIn = true;
            mindustry.ui.sidebar.SidebarTools.register(console);

            // Register external mod tools with structured pills
            var modA = new mindustry.ui.sidebar.SidebarTool("testmod.alpha")
                .title("Alpha Tool")
                .order(5) // Even with lower numeric order, built-ins stay grouped before external tools by default
                .pill(() -> mindustry.ui.sidebar.SidebarToolPill.of("Alpha 100%"));
            var modB = new mindustry.ui.sidebar.SidebarTool("testmod.beta")
                .title("Beta Tool")
                .order(10)
                .pill(() -> mindustry.ui.sidebar.SidebarToolPill.of("Beta Active"));
            mindustry.ui.sidebar.SidebarTools.register(modA);
            mindustry.ui.sidebar.SidebarTools.register(modB);

            // 1. Default ordering: built-in tabs first, then external mod tools
            var ordered = mindustry.ui.sidebar.SidebarTools.all();
            assertEquals(5, ordered.size);
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CHAT, ordered.get(0).id);
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, ordered.get(1).id);
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CONSOLE, ordered.get(2).id);
            assertEquals("testmod.alpha", ordered.get(3).id);
            assertEquals("testmod.beta", ordered.get(4).id);

            // 2. Core tabs cannot be hidden or unregistered; optional built-in Console CAN be hidden and restores vanilla fallback
            mindustry.ui.sidebar.SidebarTools.setHiddenByUser(mindustry.ui.sidebar.SidebarTools.ID_CHAT, true);
            mindustry.ui.sidebar.SidebarTools.setHiddenByUser(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, true);
            assertFalse(mindustry.ui.sidebar.SidebarTools.isHiddenByUser(mindustry.ui.sidebar.SidebarTools.ID_CHAT));
            assertFalse(mindustry.ui.sidebar.SidebarTools.isHiddenByUser(mindustry.ui.sidebar.SidebarTools.ID_ALERTS));
            assertFalse(mindustry.ui.sidebar.SidebarTools.unregister(mindustry.ui.sidebar.SidebarTools.ID_CHAT));

            assertTrue(mindustry.ui.sidebar.SidebarTools.isConsoleHostedInSidebar(),
                "Console must be hosted in sidebar when leftSidebar is active and Console is shown");
            mindustry.ui.sidebar.SidebarTools.setHiddenByUser(mindustry.ui.sidebar.SidebarTools.ID_CONSOLE, true);
            assertTrue(mindustry.ui.sidebar.SidebarTools.isHiddenByUser(mindustry.ui.sidebar.SidebarTools.ID_CONSOLE));
            assertFalse(mindustry.ui.sidebar.SidebarTools.isConsoleHostedInSidebar(),
                "Hiding Console from sidebar must hand Console back to vanilla F8 Console");
            mindustry.ui.sidebar.SidebarTools.setHiddenByUser(mindustry.ui.sidebar.SidebarTools.ID_CONSOLE, false);
            assertTrue(mindustry.ui.sidebar.SidebarTools.isConsoleHostedInSidebar());

            // 3. Custom drag-reordering works directly to any index and persists in display order
            assertTrue(mindustry.ui.sidebar.SidebarTools.reorderTool("testmod.beta", 1));
            var reordered = mindustry.ui.sidebar.SidebarTools.all();
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CHAT, reordered.get(0).id);
            assertEquals("testmod.beta", reordered.get(1).id);
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, reordered.get(2).id);

            // Reordering pinned schematic tags directly by index also works cleanly
            Seq<String> prevTags = ForkQoL.getSidebarSchematicTags();
            try{
                ForkQoL.saveSidebarSchematicTags(Seq.with("Power", "Defense", "Factory"));
                assertTrue(ForkQoL.reorderSidebarSchematicTag("Factory", 0));
                Seq<String> tagsAfter = ForkQoL.getSidebarSchematicTags();
                assertEquals(Seq.with("Factory", "Power", "Defense"), tagsAfter);
                assertFalse(ForkQoL.reorderSidebarSchematicTag("Factory", 0));
            }finally{
                ForkQoL.saveSidebarSchematicTags(prevTags);
            }

            // Move beta back below console for subsequent pill order check
            assertTrue(mindustry.ui.sidebar.SidebarTools.reorderTool("testmod.beta", 3));

            // 4. Collapsed-edge pills respect user toggle, hidden state, and MAX_VISIBLE_TOOL_PILLS cap
            Seq<mindustry.ui.sidebar.SidebarTools.ResolvedPill> pills = new Seq<>();
            mindustry.ui.sidebar.SidebarTools.collectActivePills(pills);
            assertEquals(2, pills.size);
            assertEquals("testmod.beta", pills.get(0).tool.id);
            assertEquals("testmod.alpha", pills.get(1).tool.id);

            mindustry.ui.sidebar.SidebarTools.setPillEnabledByUser("testmod.beta", false);
            mindustry.ui.sidebar.SidebarTools.collectActivePills(pills);
            assertEquals(1, pills.size);
            assertEquals("testmod.alpha", pills.get(0).tool.id);

            // Register 6 more pill-bearing mod tools to verify hard cap of MAX_VISIBLE_TOOL_PILLS (5)
            for(int k = 0; k < 6; k++){
                int idx = k;
                mindustry.ui.sidebar.SidebarTools.register(
                    new mindustry.ui.sidebar.SidebarTool("testmod.extra" + idx)
                        .title("Extra " + idx)
                        .pill(() -> mindustry.ui.sidebar.SidebarToolPill.of("Extra " + idx))
                );
            }
            mindustry.ui.sidebar.SidebarTools.collectActivePills(pills);
            assertEquals(mindustry.ui.sidebar.SidebarTools.MAX_VISIBLE_TOOL_PILLS, pills.size,
                "Collapsed-edge pills must be capped so mods cannot flood the HUD");

            // 5. Per-tool crash isolation catches exceptions without throwing and suppresses broken pills
            var buggy = new mindustry.ui.sidebar.SidebarTool("testmod.buggy")
                .title("Buggy Tool")
                .pill(() -> { throw new IllegalStateException("boom in pill"); });
            mindustry.ui.sidebar.SidebarTools.register(buggy);
            var buggyRec = mindustry.ui.sidebar.SidebarTools.getRecord("testmod.buggy");
            assertNotNull(buggyRec);
            assertFalse(buggyRec.faulted);

            boolean ran = mindustry.ui.sidebar.SidebarTools.runIsolated(buggyRec, "onUpdate", () -> {
                throw new RuntimeException("boom in update");
            });
            assertFalse(ran);
            assertTrue(buggyRec.faulted, "Exception must mark tool record faulted");
            assertEquals("onUpdate", buggyRec.faultStage);
            assertNotNull(buggyRec.lastError);

            // Faulted tool must never appear in collapsed pills, and retryTool clears fault cleanly
            mindustry.ui.sidebar.SidebarTools.collectActivePills(pills);
            assertFalse(pills.contains(p -> p.tool.id.equals("testmod.buggy")));
            mindustry.ui.sidebar.SidebarTools.retryTool("testmod.buggy");
            assertFalse(buggyRec.faulted);

            // 6. Reset restores default order, visibility, and pills; unregister removes external tool cleanly
            mindustry.ui.sidebar.SidebarTools.resetUserPreferences();
            assertTrue(mindustry.ui.sidebar.SidebarTools.isPillEnabledByUser("testmod.beta"));
            assertTrue(mindustry.ui.sidebar.SidebarTools.unregister("testmod.buggy"));
            assertFalse(mindustry.ui.sidebar.SidebarTools.isRegistered("testmod.buggy"));

            // 7. Dynamic headerTitleSupplier must not overwrite canonical resolveTitle() shown in Manage Sidebar
            var dynamicTool = new mindustry.ui.sidebar.SidebarTool("testmod.dynamic")
                .title("Schematics")
                .headerTitleSupplier(() -> "Power Tag");
            assertEquals("Schematics", dynamicTool.resolveTitle());
            assertEquals("Power Tag", dynamicTool.resolveHeaderTitle());

            // 8. When leftSidebar is disabled, isConsoleHostedInSidebar returns false
            ForkQoL.leftSidebar = false;
            assertFalse(mindustry.ui.sidebar.SidebarTools.isConsoleHostedInSidebar());
        }finally{
            ForkQoL.leftSidebar = prevLeftSidebar;
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testModHudMergerManualDockUndockAndBackgroundTick(){
        try{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            var hudGroup = new arc.scene.ui.layout.WidgetGroup();
            hudGroup.setSize(1280f, 720f);

            // 1. Built-in HUD element snapshotted before mods load -> must never appear as a mod panel
            var builtInBox = new arc.scene.ui.layout.Table();
            builtInBox.name = "vanilla-box";
            builtInBox.setSize(200f, 100f);
            hudGroup.addChild(builtInBox);
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(hudGroup);

            // 2. Third-party mod panel wrapped in a full-screen fillParent Table (classic Mindustry mod pattern)
            final int[] actTicks = {0};
            var innerModPanel = new arc.scene.ui.layout.Table(){
                @Override
                public void act(float delta){
                    super.act(delta);
                    actTicks[0]++;
                }
            };
            innerModPanel.name = "time-control";
            innerModPanel.setSize(180f, 44f);

            var fillWrapper = new arc.scene.ui.layout.Table();
            fillWrapper.setFillParent(true);
            fillWrapper.setSize(1280f, 720f);
            fillWrapper.bottom().left();
            var origCell = fillWrapper.add(innerModPanel).size(180f, 44f);
            fillWrapper.layout();
            hudGroup.addChild(fillWrapper);

            // Full-screen world overlay added by a mod -> must be filtered out as non-dockable
            var fullOverlay = new arc.scene.Element();
            fullOverlay.name = "world-canvas-overlay";
            fullOverlay.setSize(1280f, 720f);
            hudGroup.addChild(fullOverlay);

            // Detection finds ONLY the unwrapped mod panel (not builtInBox, not fullOverlay), and nothing is auto-docked
            var detected = mindustry.ui.sidebar.ModHudMerger.detectPanels(hudGroup);
            assertEquals(1, detected.size, "Must detect exactly the 1 compact mod HUD panel");
            var panel = detected.first();
            assertSame(innerModPanel, panel.target, "Must unwrap full-screen alignment wrapper to reach inner mod panel");
            assertEquals("Time Control", panel.title);
            assertFalse(panel.docked, "Manual pick only: nothing may be auto-docked");
            assertFalse(mindustry.ui.sidebar.SidebarTools.isRegistered(mindustry.ui.sidebar.ModHudMerger.TOOL_ID_PREFIX + panel.key));

            // 3. Dock the panel -> registers its own SidebarTool, preserves original Table cell via placeholder
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(panel));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.isDocked(panel.key));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.isSavedForDocking(panel.key));
            assertNotSame(innerModPanel, origCell.get(), "Original Table cell must hold placeholder while docked");

            String toolId = mindustry.ui.sidebar.ModHudMerger.getToolIdForPanel(panel.key);
            var tool = mindustry.ui.sidebar.SidebarTools.get(toolId);
            assertNotNull(tool, "Docked mod panel must register a SidebarTool on the rail");
            assertEquals("Time Control", tool.resolveTitle());

            // Build its drawer page and verify background ticking while sidebar is collapsed (!visibleInDrawer)
            var drawerPage = new arc.scene.ui.layout.Table();
            tool.pageBuilder.get(drawerPage, new mindustry.ui.sidebar.SidebarToolContext(){
                @Override public String id(){ return toolId; }
                @Override public boolean isExpanded(){ return false; }
                @Override public boolean isActive(){ return false; }
                @Override public boolean isVisibleInDrawer(){ return false; }
                @Override public void open(boolean focusInput){}
                @Override public void close(){}
                @Override public void setPinned(boolean pinned){}
                @Override public boolean isPinned(){ return false; }
                @Override public void focusField(arc.scene.ui.TextField field){}
                @Override public void blurInputs(){}
                @Override public void snapScrollBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void scrollToBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void guardScrollFocus(arc.scene.ui.ScrollPane pane){}
                @Override public void refreshHeader(){}
                @Override public void refreshPills(){}
                @Override public mindustry.core.SidebarAlerts alerts(){ return null; }
            });
            assertTrue(innerModPanel.hasParent(), "Docked mod panel must be mounted inside its sidebar tool page");

            int beforeTicks = actTicks[0];
            tool.onUpdate.get(false, null); // collapsed -> must tick in background
            assertEquals(beforeTicks + 1, actTicks[0], "Docked mod panel must tick in background while collapsed");
            tool.onUpdate.get(true, null); // visible in drawer -> Scene.act handles it, must not double-tick
            assertEquals(beforeTicks + 1, actTicks[0], "Docked mod panel must not double-tick when visible in drawer");

            // 4. Undock -> unregisters SidebarTool, restores exact original element into original Cell, forgets pref
            assertTrue(mindustry.ui.sidebar.ModHudMerger.undock(panel.key));
            assertFalse(mindustry.ui.sidebar.ModHudMerger.isDocked(panel.key));
            assertFalse(mindustry.ui.sidebar.ModHudMerger.isSavedForDocking(panel.key));
            assertFalse(mindustry.ui.sidebar.SidebarTools.isRegistered(toolId));
            assertSame(innerModPanel, origCell.get(), "Undock must restore the exact mod panel back into its original Table cell");

            // 5. Real-world mod attachment patterns that previously failed detection:
            // (a) Mod panel injected inside built-in "overlaymarker" -> "waves" container
            var sceneRoot = new arc.scene.ui.layout.WidgetGroup();
            sceneRoot.setSize(1280f, 720f);
            sceneRoot.addChild(hudGroup);

            var overlayMarker = new arc.scene.ui.layout.Table();
            overlayMarker.name = "overlaymarker";
            overlayMarker.setFillParent(true);
            overlayMarker.setSize(1280f, 720f);
            var wavesTable = new arc.scene.ui.layout.Table();
            wavesTable.name = "waves";
            var vanillaStatus = new arc.scene.ui.layout.Table();
            vanillaStatus.name = "status";
            wavesTable.add(vanillaStatus).row();
            overlayMarker.add(wavesTable);
            hudGroup.addChild(overlayMarker);

            var opaqueBuiltIn = new arc.scene.ui.layout.Table();
            opaqueBuiltIn.name = "vanilla-dynamic-box";
            hudGroup.addChild(opaqueBuiltIn);

            // Re-snapshot built-ins recursively BEFORE adding new mod patterns
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(sceneRoot, hudGroup);
            mindustry.ui.sidebar.ModHudMerger.markBuiltInTree(opaqueBuiltIn);

            // Dynamic vanilla children added inside opaque built-ins ("status", opaqueBuiltIn) AND rebuilt PlacementFragment ("placement") must NEVER be detected
            var dynamicStatusChild = new arc.scene.ui.layout.Table();
            dynamicStatusChild.setSize(120f, 32f);
            vanillaStatus.add(dynamicStatusChild);
            var dynamicOpaqueChild = new arc.scene.ui.layout.Table();
            dynamicOpaqueChild.setSize(120f, 32f);
            opaqueBuiltIn.add(dynamicOpaqueChild);
            var rebuiltPlacement = new arc.scene.ui.layout.Table();
            rebuiltPlacement.name = "placement";
            rebuiltPlacement.setFillParent(true);
            rebuiltPlacement.setSize(1280f, 720f);
            var rebuiltPlacementInner = new arc.scene.ui.layout.Table();
            rebuiltPlacementInner.setSize(280f, 220f);
            rebuiltPlacement.bottom().right().add(rebuiltPlacementInner).size(280f, 220f);
            hudGroup.addChild(rebuiltPlacement);

            // (a) Mod injects panel directly into built-in "waves"
            var wavesModPanel = new arc.scene.ui.layout.Table();
            wavesModPanel.name = "scheme-size-bar";
            wavesModPanel.setSize(160f, 40f);
            var wavesModCell = wavesTable.add(wavesModPanel).size(160f, 40f);

            // (b) Multi-child fillParent Table directly on hudGroup (e.g. hudGroup.fill(t -> { t.bottom().left(); t.add(a); t.add(b); }))
            var multiChildFill = new arc.scene.ui.layout.Table();
            multiChildFill.name = "mi2-toolbar";
            multiChildFill.setFillParent(true);
            multiChildFill.setSize(1280f, 720f);
            multiChildFill.bottom().left().marginTop(120f);
            var btnA = new arc.scene.Element();
            btnA.setSize(40f, 40f);
            var btnB = new arc.scene.Element();
            btnB.setSize(40f, 40f);
            multiChildFill.add(btnA).size(40f, 40f);
            multiChildFill.add(btnB).size(40f, 40f);
            multiChildFill.layout();
            hudGroup.addChild(multiChildFill);

            // (c) Full-screen transparent WidgetGroup holding 2 floating mod windows
            var modLayer = new arc.scene.ui.layout.WidgetGroup();
            modLayer.setFillParent(true);
            modLayer.setSize(1280f, 720f);
            modLayer.touchable = arc.scene.event.Touchable.childrenOnly;
            var win1 = new arc.scene.ui.layout.Table();
            win1.name = "mod-window-one";
            win1.setSize(200f, 120f);
            var win2 = new arc.scene.ui.layout.Table();
            win2.name = "mod-window-two";
            win2.setSize(200f, 120f);
            modLayer.addChild(win1);
            modLayer.addChild(win2);
            hudGroup.addChild(modLayer);

            // (d) Mod panel attached directly to Core.scene.root (plus transient vanilla toast/tooltip that must be skipped)
            var sceneRootMod = new arc.scene.ui.layout.Table();
            sceneRootMod.name = "floating-scene-mod";
            sceneRootMod.setSize(150f, 60f);
            sceneRoot.addChild(sceneRootMod);

            var fakeTooltip = new arc.scene.ui.layout.Table();
            fakeTooltip.name = "__tooltip__";
            fakeTooltip.setSize(100f, 30f);
            sceneRoot.addChild(fakeTooltip);

            var fakeToast = new arc.scene.ui.layout.Table();
            fakeToast.name = "__toast__";
            fakeToast.setSize(200f, 50f);
            sceneRoot.addChild(fakeToast);

            // (e) Mod panel temporarily hidden while dialog is open (!Core.scene.hasDialog())
            var dialogHiddenMod = new arc.scene.ui.layout.Table();
            dialogHiddenMod.name = "dialog-hidden-hud";
            dialogHiddenMod.setSize(140f, 44f);
            dialogHiddenMod.visible = false;
            hudGroup.addChild(dialogHiddenMod);

            // Scan with includeHidden = true (Manage Sidebar mode): must find all 6 new panels (time-control + 6 = 7? wait: time-control was snapshotted above!)
            var allDetected = mindustry.ui.sidebar.ModHudMerger.detectPanels(hudGroup, sceneRoot, true);
            assertEquals(6, allDetected.size, "Must detect waves-nested, multi-child fillParent, 2 WidgetGroup windows, scene-root mod, and dialog-hidden mod (ignoring built-ins/toasts/tooltips)");
            assertTrue(allDetected.contains(p -> p.target == wavesModPanel), "Must detect mod panel inside built-in waves container");
            assertTrue(allDetected.contains(p -> p.target == multiChildFill), "Must detect multi-child fillParent Table with compact content");
            assertTrue(allDetected.contains(p -> p.target == win1), "Must detect window 1 inside transparent mod WidgetGroup");
            assertTrue(allDetected.contains(p -> p.target == win2), "Must detect window 2 inside transparent mod WidgetGroup");
            assertTrue(allDetected.contains(p -> p.target == sceneRootMod), "Must detect mod panel attached directly to Core.scene.root");
            assertTrue(allDetected.contains(p -> p.target == dialogHiddenMod), "Must detect mod panel temporarily hidden while dialog is open");

            // Visible-only scan (Pick on Screen mode) omits dialogHiddenMod while keeping the 5 visible panels
            var visibleOnly = mindustry.ui.sidebar.ModHudMerger.detectPanels(hudGroup, sceneRoot, false);
            assertEquals(5, visibleOnly.size);
            assertFalse(visibleOnly.contains(p -> p.target == dialogHiddenMod));

            // Dock & undock multi-child fillParent Table: clears fillParent & marginTop while docked, restores both on undock
            var multiPanel = allDetected.find(p -> p.target == multiChildFill);
            assertNotNull(multiPanel);
            float origMarginTop = multiChildFill.getMarginTop();
            assertTrue(origMarginTop > 50f);
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(multiPanel));
            assertFalse(multiChildFill.fillParent, "Docked multi-child fillParent Table must disable fillParent");
            assertTrue(multiChildFill.getMarginTop() < 20f, "Docked multi-child fillParent Table must strip huge screen-positioning margin");
            assertTrue(mindustry.ui.sidebar.ModHudMerger.undock(multiPanel.key));
            assertTrue(multiChildFill.fillParent, "Undock must restore fillParent");
            assertEquals(origMarginTop, multiChildFill.getMarginTop(), 1f, "Undock must restore original marginTop");

            // Dock & undock panel nested inside built-in "waves" restores exact original Cell
            var wavesPanel = allDetected.find(p -> p.target == wavesModPanel);
            assertNotNull(wavesPanel);
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(wavesPanel));
            assertNotSame(wavesModPanel, wavesModCell.get());
            assertTrue(mindustry.ui.sidebar.ModHudMerger.undock(wavesPanel.key));
            assertSame(wavesModPanel, wavesModCell.get());
        }finally{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testModHudMergerWithMi2uPatterns(){
        try{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            var sceneRoot = new arc.scene.ui.layout.WidgetGroup();
            sceneRoot.setSize(1280f, 720f);
            var hudGroup = new arc.scene.ui.layout.WidgetGroup();
            hudGroup.setSize(1280f, 720f);
            sceneRoot.addChild(hudGroup);
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(sceneRoot, hudGroup);

            // 1. Faithful MI2U Mindow2 simulation: overrides act() to force setPosition(curx, cury) + pack() every frame,
            //    has custom scale (1.25x), and opens sibling windows via child.addTo(this.parent).
            class FakeMindow2 extends arc.scene.ui.layout.Table{
                float curx, cury;
                FakeMindow2(String name, float w, float h, float curx, float cury, float scale){
                    this.name = name;
                    this.curx = curx;
                    this.cury = cury;
                    setSize(w, h);
                    setScale(scale);
                    setTransform(true);
                    add(new arc.scene.Element()).size(w, h);
                    pack();
                }

                @Override
                public void act(float delta){
                    super.act(delta);
                    setPosition(curx, cury);
                    pack();
                }
            }

            class FakePopupTable extends arc.scene.ui.layout.Table{
                FakePopupTable(){
                    add(new arc.scene.Element()).size(180f, 90f);
                    pack();
                }
            }

            var mi2ui = new FakeMindow2("MI2UI", 200f, 120f, 780f, 410f, 1.25f);
            var aiMindow = new FakeMindow2("AIMindow", 180f, 100f, 420f, 300f, 1.0f);
            sceneRoot.addChild(mi2ui);

            // 2. MI2U non-dockable overlays that MUST NOT be detected as false positives:
            // (a) BuildingInventory.group: fillParent + Touchable.disabled world-projected overlay layer with 3 children
            var buildingInvGroup = new arc.scene.ui.layout.WidgetGroup();
            buildingInvGroup.setFillParent(true);
            buildingInvGroup.setSize(1280f, 720f);
            buildingInvGroup.touchable = arc.scene.event.Touchable.disabled;
            for(int i = 0; i < 3; i++){
                var badge = new arc.scene.Element();
                badge.setSize(48f, 48f);
                badge.touchable = arc.scene.event.Touchable.disabled;
                buildingInvGroup.addChild(badge);
            }
            hudGroup.addChild(buildingInvGroup);

            // (b) HoverTopTable mouse-follower permanently on Core.scene.root with Touchable.disabled & no active actions
            var hoverTop = new arc.scene.ui.layout.Table();
            hoverTop.touchable = arc.scene.event.Touchable.disabled;
            hoverTop.add(new arc.scene.Element()).size(220f, 80f);
            hoverTop.pack();
            sceneRoot.addChild(hoverTop);

            // (c) PopupTable AND anonymous subclass of PopupTable (like MI2U's LogicHelperMindow$1) on Core.scene.root
            var popupTable = new FakePopupTable();
            sceneRoot.addChild(popupTable);
            var anonPopup = new FakePopupTable(){};
            sceneRoot.addChild(anonPopup);

            // (d) MonitorCanvas (0x0 unlaid-out WidgetGroup on Core.scene.root with children)
            var monitorCanvas = new arc.scene.ui.layout.WidgetGroup();
            var monitorChild = new arc.scene.ui.layout.Table();
            monitorChild.setSize(120f, 60f);
            monitorCanvas.addChild(monitorChild);
            sceneRoot.addChild(monitorCanvas);

            // Detection MUST find ONLY MI2UI — zero false positives from BuildingInventory, HoverTopTable, PopupTable, or MonitorCanvas!
            var detected = mindustry.ui.sidebar.ModHudMerger.detectPanels(hudGroup, sceneRoot, true);
            assertEquals(1, detected.size, "Must detect only MI2UI and filter out all MI2U overlays/popups/canvases");
            var mi2Panel = detected.first();
            assertSame(mi2ui, mi2Panel.target);
            assertEquals("MI2UI", mi2Panel.title);

            // 3. Dock MI2UI and mount it into its sidebar page
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(mi2Panel));
            String toolId = mindustry.ui.sidebar.ModHudMerger.getToolIdForPanel(mi2Panel.key);
            var tool = mindustry.ui.sidebar.SidebarTools.get(toolId);
            assertNotNull(tool);

            var drawerPage = new arc.scene.ui.layout.Table();
            tool.pageBuilder.get(drawerPage, new mindustry.ui.sidebar.SidebarToolContext(){
                @Override public String id(){ return toolId; }
                @Override public boolean isExpanded(){ return true; }
                @Override public boolean isActive(){ return true; }
                @Override public boolean isVisibleInDrawer(){ return true; }
                @Override public void open(boolean focusInput){}
                @Override public void close(){}
                @Override public void setPinned(boolean pinned){}
                @Override public boolean isPinned(){ return false; }
                @Override public void focusField(arc.scene.ui.TextField field){}
                @Override public void blurInputs(){}
                @Override public void snapScrollBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void scrollToBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void guardScrollFocus(arc.scene.ui.ScrollPane pane){}
                @Override public void refreshHeader(){}
                @Override public void refreshPills(){}
                @Override public mindustry.core.SidebarAlerts alerts(){ return null; }
            });

            // (a) Even after act(), DockedHostGroup pins Mindow2 back to (0, 0) instead of letting curx/cury fling it off-screen!
            var host = mi2ui.parent;
            assertNotNull(host);
            host.act(1f / 60f);
            assertEquals(0f, mi2ui.x, 1e-3f, "DockedHostGroup must pin self-positioning Mindow2 x to 0");
            assertEquals(0f, mi2ui.y, 1e-3f, "DockedHostGroup must pin self-positioning Mindow2 y to 0");

            // (b) Scale-aware preferred dimensions (200 * 1.25 = 250, 120 * 1.25 = 150) prevent clipping in ScrollPane
            assertEquals(250f, host.getPrefWidth(), 1f, "DockedHostGroup must report scale-aware preferred width");
            assertEquals(150f, host.getPrefHeight(), 1f, "DockedHostGroup must report scale-aware preferred height");

            // (c) Sibling window opened via aiMindow.addTo(mi2ui.parent) MUST forward to Core.scene.root, NOT trap inside MI2UI's scroll pane!
            mi2ui.parent.addChild(aiMindow);
            assertSame(sceneRoot, aiMindow.parent, "Secondary Mindow opened via addTo(mi2ui.parent) must forward to original Core.scene.root");

            // (d) Newly opened AIMindow (compact 100px) auto-groups with compact MI2UI under Smart Hybrid!
            var detectedWithAi = mindustry.ui.sidebar.ModHudMerger.detectPanels(hudGroup, sceneRoot, true);
            assertEquals(2, detectedWithAi.size);
            var aiPanel = detectedWithAi.find(p -> p.target == aiMindow);
            assertNotNull(aiPanel);
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(aiPanel));
            String aiToolId = mindustry.ui.sidebar.ModHudMerger.getToolIdForPanel(aiPanel.key);
            var aiTool = mindustry.ui.sidebar.SidebarTools.get(aiToolId);
            assertNotNull(aiTool);
            var aiPage = new arc.scene.ui.layout.Table();
            aiTool.pageBuilder.get(aiPage, new mindustry.ui.sidebar.SidebarToolContext(){
                @Override public String id(){ return aiToolId; }
                @Override public boolean isExpanded(){ return true; }
                @Override public boolean isActive(){ return true; }
                @Override public boolean isVisibleInDrawer(){ return true; }
                @Override public void open(boolean focusInput){}
                @Override public void close(){}
                @Override public void setPinned(boolean pinned){}
                @Override public boolean isPinned(){ return false; }
                @Override public void focusField(arc.scene.ui.TextField field){}
                @Override public void blurInputs(){}
                @Override public void snapScrollBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void scrollToBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void guardScrollFocus(arc.scene.ui.ScrollPane pane){}
                @Override public void refreshHeader(){}
                @Override public void refreshPills(){}
                @Override public mindustry.core.SidebarAlerts alerts(){ return null; }
            });

            // (e) Clicking MI2U's own 'X' close button (aiMindow.remove()) cleanly retires AIMindow without disturbing MI2UI or resurrecting AIMindow
            aiMindow.remove();
            aiTool.onUpdate.get(true, null);
            assertFalse(mindustry.ui.sidebar.ModHudMerger.isDocked(aiPanel.key), "Mod closing a docked Mindow must retire its docked entry");
            assertNull(aiMindow.parent, "Mod-closed Mindow must remain closed (not resurrected onto sceneRoot)");
            assertTrue(mindustry.ui.sidebar.ModHudMerger.isDocked(mi2Panel.key), "Sibling MI2UI must remain docked after AIMindow closes");

            // (f) Explicitly clicking Undock on MI2UI restores it cleanly back onto Core.scene.root and removes the now-empty tab
            assertTrue(mindustry.ui.sidebar.ModHudMerger.undock(mi2Panel.key));
            assertFalse(mindustry.ui.sidebar.SidebarTools.isRegistered(aiToolId), "Empty mod tab must unregister once last panel undocks");
            assertSame(sceneRoot, mi2ui.parent, "Undock must restore MI2UI cleanly onto Core.scene.root");
        }finally{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testModHudReflowNonDestructiveWrapRebuildAndRestore(){
        assertTrue(mindustry.ui.sidebar.ModHudReflow.isAvailable(), "Arc Table/Cell reflection must be available");
        try{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            var reflow = new mindustry.ui.sidebar.ModHudReflow();

            // 1. Wide 1-row 8-button toolbar (400px wide) -> reflows into 260px budget without reparenting!
            var toolbar = new arc.scene.ui.layout.Table();
            var buttons = new arc.struct.Seq<arc.scene.Element>();
            var cells = new arc.struct.Seq<arc.scene.ui.layout.Cell<?>>();
            for(int i = 0; i < 8; i++){
                var btn = new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle());
                btn.setSize(50f, 40f);
                buttons.add(btn);
                cells.add(toolbar.add(btn).size(50f, 40f));
            }
            toolbar.pack();
            assertEquals(1, toolbar.getRows());
            assertEquals(8, toolbar.getColumns());
            assertEquals(400f, toolbar.getPrefWidth(), 2f);

            assertTrue(reflow.sync(toolbar, 260f));
            toolbar.pack();
            assertEquals(2, toolbar.getRows(), "8x50px toolbar must wrap to 2 rows inside 260px");
            assertEquals(5, toolbar.getColumns(), "5x50px = 250px fits on row 1");
            assertTrue(toolbar.getPrefWidth() <= 262f, "Reflowed toolbar width must fit 260px budget");
            // Zero reparenting: every button stays in exact original Table & Cell!
            for(int i = 0; i < 8; i++){
                assertSame(toolbar, buttons.get(i).parent);
                assertSame(buttons.get(i), cells.get(i).get());
            }

            // Idle re-sync does zero work
            assertFalse(reflow.sync(toolbar, 260f), "Repeated sync with unchanged structure & width must be a no-op");

            // 2. Mod clears & rebuilds the toolbar (simulating timer/click rebuild) -> re-wraps immediately!
            toolbar.clear();
            for(int i = 0; i < 8; i++){
                var btn = new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle());
                toolbar.add(btn).size(50f, 40f);
            }
            toolbar.pack();
            assertEquals(1, toolbar.getRows());
            assertTrue(reflow.sync(toolbar, 260f), "Rebuilt table must be detected and re-wrapped immediately");
            toolbar.pack();
            assertEquals(2, toolbar.getRows());

            // Restore returns exact original 1x8 horizontal layout
            reflow.restoreAll();
            toolbar.pack();
            assertEquals(1, toolbar.getRows(), "restoreAll must return toolbar to original 1-row layout");
            assertEquals(8, toolbar.getColumns());
            assertEquals(400f, toolbar.getPrefWidth(), 2f);

            // 3. Uniform 9-column tile grid inside an explicit fixed-width wrapper (exact MI2U EmojiMindow pattern)
            var emojiOuter = new arc.scene.ui.layout.Table();
            var emojiGrid = new arc.scene.ui.layout.Table();
            for(int i = 0; i < 18; i++){
                var b = new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle());
                emojiGrid.add(b).size(40f, 40f);
                if((i + 1) % 9 == 0) emojiGrid.row();
            }
            emojiOuter.add(emojiGrid).width(372f);
            emojiOuter.pack();
            assertEquals(372f, emojiOuter.getPrefWidth(), 2f);
            assertEquals(9, emojiGrid.getColumns());
            assertEquals(2, emojiGrid.getRows());

            assertTrue(reflow.sync(emojiOuter, 260f));
            emojiOuter.pack();
            assertTrue(emojiOuter.getPrefWidth() <= 262f, "Outer fixed-width container cell must clamp to 260px budget");
            assertEquals(6, emojiGrid.getColumns(), "9x40px uniform button grid must re-wrap to 6 columns (240px)");
            assertEquals(3, emojiGrid.getRows(), "18 tiles at 6 cols must become 3 rows");

            reflow.restoreAll();
            emojiOuter.pack();
            assertEquals(372f, emojiOuter.getPrefWidth(), 2f, "restoreAll must restore fixed-width wrapper to 372px");
            assertEquals(9, emojiGrid.getColumns(), "restoreAll must restore 9-column grid");
            assertEquals(2, emojiGrid.getRows());

            // 4. Heterogeneous multi-row form ([Element][Slider][Element]) must NOT break columns mid-row
            var form = new arc.scene.ui.layout.Table();
            var sliderStyle = new arc.scene.ui.Slider.SliderStyle();
            for(int r = 0; r < 2; r++){
                form.add(new arc.scene.Element()).size(120f, 30f);
                form.add(new arc.scene.ui.Slider(0f, 100f, 1f, false, sliderStyle)).size(160f, 30f);
                form.add(new arc.scene.Element()).size(80f, 30f);
                form.row();
            }
            form.pack();
            assertEquals(2, form.getRows());
            assertEquals(3, form.getColumns());
            reflow.sync(form, 260f);
            form.pack();
            assertEquals(2, form.getRows(), "Heterogeneous form with Sliders must keep its row/column structure intact");
            assertEquals(3, form.getColumns());

            // 5. Layout mode switching via ModHudMerger (Reflow -> Fit -> 100% Native -> Reflow)
            var hud = new arc.scene.ui.layout.WidgetGroup();
            hud.setSize(1280f, 720f);
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(hud);

            // An indivisible 400px widget -> in Reflow/Fit gets scaled down (~0.69x), in Native stays 1.0x
            var wideWidget = new arc.scene.ui.layout.Table();
            wideWidget.name = "wide-chart";
            wideWidget.add(new arc.scene.Element()).size(400f, 100f);
            wideWidget.pack();
            hud.addChild(wideWidget);

            var detected = mindustry.ui.sidebar.ModHudMerger.detectPanels(hud, null, true);
            assertEquals(1, detected.size);
            var p = detected.first();
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(p));
            var tool = mindustry.ui.sidebar.SidebarTools.get(mindustry.ui.sidebar.ModHudMerger.getToolIdForPanel(p.key));
            assertNotNull(tool);
            var page = new arc.scene.ui.layout.Table();
            tool.pageBuilder.get(page, new mindustry.ui.sidebar.SidebarToolContext(){
                @Override public String id(){ return tool.id; }
                @Override public boolean isExpanded(){ return true; }
                @Override public boolean isActive(){ return true; }
                @Override public boolean isVisibleInDrawer(){ return true; }
                @Override public void open(boolean focusInput){}
                @Override public void close(){}
                @Override public void setPinned(boolean pinned){}
                @Override public boolean isPinned(){ return false; }
                @Override public void focusField(arc.scene.ui.TextField field){}
                @Override public void blurInputs(){}
                @Override public void snapScrollBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void scrollToBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void guardScrollFocus(arc.scene.ui.ScrollPane pane){}
                @Override public void refreshHeader(){}
                @Override public void refreshPills(){}
                @Override public mindustry.core.SidebarAlerts alerts(){ return null; }
            });

            // Default Reflow mode falls back to fit-scale on indivisible 400px widget (clamped >= MIN_FIT_SCALE)
            assertEquals(mindustry.ui.sidebar.ModHudMerger.LayoutMode.reflow, mindustry.ui.sidebar.ModHudMerger.getLayoutMode(p.key));
            float scaledInReflow = mindustry.ui.sidebar.ModHudMerger.getHostScale(p.key);
            assertTrue(scaledInReflow >= mindustry.ui.sidebar.ModHudMerger.MIN_FIT_SCALE && scaledInReflow < 0.9f,
                "Indivisible 400px widget must fit-scale down safely, got " + scaledInReflow);

            // Cycle to Fit -> still fit-scaled; cycle to 100% Native -> hostScale == 1.0f!
            assertEquals(mindustry.ui.sidebar.ModHudMerger.LayoutMode.fitScale, mindustry.ui.sidebar.ModHudMerger.cycleLayoutMode(p.key));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.getHostScale(p.key) < 0.9f);
            assertEquals(mindustry.ui.sidebar.ModHudMerger.LayoutMode.nativeSize, mindustry.ui.sidebar.ModHudMerger.cycleLayoutMode(p.key));
            assertEquals(1f, mindustry.ui.sidebar.ModHudMerger.getHostScale(p.key), 1e-3f);
            assertEquals(mindustry.ui.sidebar.ModHudMerger.LayoutMode.reflow, mindustry.ui.sidebar.ModHudMerger.cycleLayoutMode(p.key));
        }finally{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testModHudSmartHybridGroupingSplitMergeAndCollapse(){
        try{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            var hud = new arc.scene.ui.layout.WidgetGroup();
            hud.setSize(1280f, 720f);
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(hud);

            var smallA = new arc.scene.ui.layout.Table();
            smallA.name = "time-control";
            smallA.add(new arc.scene.Element()).size(180f, 44f);
            smallA.pack();
            hud.addChild(smallA);

            var smallB = new arc.scene.ui.layout.Table();
            smallB.name = "scheme-size";
            smallB.add(new arc.scene.Element()).size(180f, 48f);
            smallB.pack();
            hud.addChild(smallB);

            var tallC = new arc.scene.ui.layout.Table();
            tallC.name = "big-wave-list";
            tallC.add(new arc.scene.Element()).size(260f, 360f);
            tallC.pack();
            hud.addChild(tallC);

            var detected = mindustry.ui.sidebar.ModHudMerger.detectPanels(hud, null, true);
            assertEquals(3, detected.size);
            var pA = detected.find(p -> p.target == smallA);
            var pB = detected.find(p -> p.target == smallB);
            var pC = detected.find(p -> p.target == tallC);

            // 1. Dock first compact panel -> 1 rail tab
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(pA));
            assertEquals(1, mindustry.ui.sidebar.ModHudMerger.groupCount());

            // 2. Dock second compact panel -> Smart Hybrid upgrades both into 1 shared "Mod Tools" tab!
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(pB));
            assertEquals(1, mindustry.ui.sidebar.ModHudMerger.groupCount(), "Two compact mod panels must auto-group into 1 shared tab");
            assertEquals(mindustry.ui.sidebar.ModHudMerger.GROUP_SHARED_TOOLS, mindustry.ui.sidebar.ModHudMerger.getGroupIdForPanel(pA.key));
            assertEquals(mindustry.ui.sidebar.ModHudMerger.GROUP_SHARED_TOOLS, mindustry.ui.sidebar.ModHudMerger.getGroupIdForPanel(pB.key));
            assertEquals(2, mindustry.ui.sidebar.ModHudMerger.groupSize(mindustry.ui.sidebar.ModHudMerger.GROUP_SHARED_TOOLS));

            // 3. Dock tall panel (360px > 230dp) -> gets its own dedicated rail tab!
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(pC));
            assertEquals(2, mindustry.ui.sidebar.ModHudMerger.groupCount(), "Tall panel must get its own dedicated rail tab");
            assertNotEquals(mindustry.ui.sidebar.ModHudMerger.GROUP_SHARED_TOOLS, mindustry.ui.sidebar.ModHudMerger.getGroupIdForPanel(pC.key));

            // 4. Split smallA out to its own tab -> 3 rail tabs
            assertTrue(mindustry.ui.sidebar.ModHudMerger.splitToOwnTab(pA.key));
            assertEquals(3, mindustry.ui.sidebar.ModHudMerger.groupCount());
            assertEquals("solo:" + pA.key, mindustry.ui.sidebar.ModHudMerger.getGroupIdForPanel(pA.key));
            assertEquals(1, mindustry.ui.sidebar.ModHudMerger.groupSize(mindustry.ui.sidebar.ModHudMerger.GROUP_SHARED_TOOLS));

            // 5. Merge tallC into Mod Tools -> 2 rail tabs, Mod Tools holds smallB + tallC
            assertTrue(mindustry.ui.sidebar.ModHudMerger.mergeIntoGroup(pC.key, mindustry.ui.sidebar.ModHudMerger.GROUP_SHARED_TOOLS));
            assertEquals(2, mindustry.ui.sidebar.ModHudMerger.groupCount());
            assertEquals(2, mindustry.ui.sidebar.ModHudMerger.groupSize(mindustry.ui.sidebar.ModHudMerger.GROUP_SHARED_TOOLS));

            // 6. Collapsing a card toggles & persists cleanly
            assertFalse(mindustry.ui.sidebar.ModHudMerger.isCardCollapsed(pB.key));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.toggleCardCollapsed(pB.key));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.isCardCollapsed(pB.key));
            assertFalse(mindustry.ui.sidebar.ModHudMerger.toggleCardCollapsed(pB.key));

            // 7. Undock all -> 0 groups, all panels restored to hud
            assertTrue(mindustry.ui.sidebar.ModHudMerger.undock(pA.key));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.undock(pB.key));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.undock(pC.key));
            assertEquals(0, mindustry.ui.sidebar.ModHudMerger.groupCount());
            assertSame(hud, smallA.parent);
            assertSame(hud, smallB.parent);
            assertSame(hud, tallC.parent);
        }finally{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testMinimapSpriteRendererSorterLightAndDuctRouterColors(){
        int w = 16, h = 16;
        mindustry.world.Tiles tiles = Vars.world.resize(w, h);
        for(int y = 0; y < h; y++){
            for(int x = 0; x < w; x++){
                tiles.set(x, y, new mindustry.world.Tile(x, y, Blocks.stone, Blocks.air, Blocks.air));
            }
        }

        // Place configured Sorter (copper), InvertedSorter (titanium), DuctRouter (plastanium), Illuminator (custom cyan), and unconfigured Sorter
        mindustry.world.Tile tSorter = tiles.getn(4, 4);
        mindustry.world.Tile tInvSorter = tiles.getn(5, 4);
        mindustry.world.Tile tDuctRouter = tiles.getn(6, 4);
        mindustry.world.Tile tLight = tiles.getn(7, 4);
        mindustry.world.Tile tEmptySorter = tiles.getn(8, 4);

        tSorter.setBlock(Blocks.sorter, Team.sharded);
        ((mindustry.world.blocks.distribution.Sorter.SorterBuild)tSorter.build).sortItem = Items.copper;

        tInvSorter.setBlock(Blocks.invertedSorter, Team.sharded);
        ((mindustry.world.blocks.distribution.Sorter.SorterBuild)tInvSorter.build).sortItem = Items.titanium;

        tDuctRouter.setBlock(Blocks.ductRouter, Team.sharded);
        ((mindustry.world.blocks.distribution.DuctRouter.DuctRouterBuild)tDuctRouter.build).sortItem = Items.plastanium;

        tLight.setBlock(Blocks.illuminator, Team.sharded);
        int customLightRgba = 0x33ccffff;
        ((mindustry.world.blocks.power.LightBlock.LightBuild)tLight.build).color = customLightRgba;

        tEmptySorter.setBlock(Blocks.sorter, Team.sharded);
        ((mindustry.world.blocks.distribution.Sorter.SorterBuild)tEmptySorter.build).sortItem = null;

        arc.graphics.Pixmap out = new arc.graphics.Pixmap(w * mindustry.graphics.MinimapSpriteRenderer.PX_PER_TILE, h * mindustry.graphics.MinimapSpriteRenderer.PX_PER_TILE);
        try{
            int[] qualities = {ForkQoL.MINIMAP_BLOCK_COLORS, ForkQoL.MINIMAP_DETAILED_SPRITES};
            for(int q : qualities){
                mindustry.graphics.MinimapSpriteRenderer.renderTile4x(out, tiles, tSorter, q, false);
                mindustry.graphics.MinimapSpriteRenderer.renderTile4x(out, tiles, tInvSorter, q, false);
                mindustry.graphics.MinimapSpriteRenderer.renderTile4x(out, tiles, tDuctRouter, q, false);
                mindustry.graphics.MinimapSpriteRenderer.renderTile4x(out, tiles, tLight, q, false);
                mindustry.graphics.MinimapSpriteRenderer.renderTile4x(out, tiles, tEmptySorter, q, false);

                assertTileColorMatchesMinimapColor(out, h, tSorter, Items.copper.color.rgba() | 0xff, "Configured Sorter must show copper color in quality " + q);
                assertTileColorMatchesMinimapColor(out, h, tInvSorter, Items.titanium.color.rgba() | 0xff, "Configured InvertedSorter must show titanium color in quality " + q);
                assertTileColorMatchesMinimapColor(out, h, tDuctRouter, Items.plastanium.color.rgba() | 0xff, "Configured DuctRouter must show plastanium color in quality " + q);
                assertTileColorMatchesMinimapColor(out, h, tLight, customLightRgba | 0xff, "Configured Illuminator must show custom RGB color in quality " + q);

                // Unconfigured Sorter falls back to standard non-zero building pixels (not copper/cyan)
                int emptyPx = out.get(tEmptySorter.x * 4 + 1, (h - 1 - tEmptySorter.y) * 4 + 1);
                assertNotEquals(0, emptyPx);
                assertNotEquals(Items.copper.color.rgba() | 0xff, emptyPx);
            }
        }finally{
            out.dispose();
        }
    }

    private static void assertTileColorMatchesMinimapColor(arc.graphics.Pixmap out, int mapH, mindustry.world.Tile tile, int expectedRgba, String msg){
        int basePx = tile.x * 4;
        int basePy = (mapH - 1 - tile.y) * 4;
        float darkMul = 1f - arc.math.Mathf.clamp(Vars.world.getDarkness(tile.x, tile.y) / 4f);
        int expR = Math.round(((expectedRgba >>> 24) & 0xff) * darkMul);
        int expG = Math.round(((expectedRgba >>> 16) & 0xff) * darkMul);
        int expB = Math.round(((expectedRgba >>> 8) & 0xff) * darkMul);
        for(int sy = 0; sy < 4; sy++){
            for(int sx = 0; sx < 4; sx++){
                int px = out.get(basePx + sx, basePy + sy);
                assertTrue(Math.abs(((px >>> 24) & 0xff) - expR) <= 2
                    && Math.abs(((px >>> 16) & 0xff) - expG) <= 2
                    && Math.abs(((px >>> 8) & 0xff) - expB) <= 2,
                    msg + " at (" + sx + "," + sy + ")");
            }
        }
    }

    @Test
    void testMultiplayerGhostPlanAssistViaRebuildArea(){
        // 1. Verify unsynced-config safety classification matches vanilla TypeIO.validClientPlanConfig
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.conveyor));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.router));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.graphitePress));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.sorter));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.invertedSorter));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.ductRouter));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.ductBridge));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.illuminator));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.door));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.switchBlock));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.unloader));
        assertFalse(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.groundFactory));

        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.microProcessor));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.logicProcessor));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.hyperProcessor));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.itemBridge));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.phaseConveyor));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.bridgeConduit));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.massDriver));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.payloadMassDriver));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.message));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.canvas));
        assertTrue(mindustry.input.InputHandler.hasUnsyncedPreviewConfig(Blocks.powerNode));

        // 2. Live rebuildArea test with teammate & enemy ghost preview plans
        mindustry.world.Tiles tiles = Vars.world.resize(20, 20);
        for(int y = 0; y < 20; y++){
            for(int x = 0; x < 20; x++){
                tiles.set(x, y, new mindustry.world.Tile(x, y, Blocks.stone, Blocks.air, Blocks.air));
            }
        }
        // Place a core so Team.sharded can legally place blocks
        tiles.getn(2, 16).setBlock(Blocks.coreShard, Team.sharded);

        mindustry.gen.Player prevPlayer = Vars.player;
        mindustry.gen.Unit localUnit = UnitTypes.alpha.spawn(Team.sharded, 40f, 40f);
        mindustry.gen.Player local = mindustry.gen.Player.create();
        local.team(Team.sharded);
        local.unit(localUnit);
        local.add();
        Vars.player = local;

        mindustry.gen.Player ally = mindustry.gen.Player.create();
        ally.team(Team.sharded);
        ally.add();

        mindustry.gen.Player enemy = mindustry.gen.Player.create();
        enemy.team(Team.crux);
        enemy.add();

        try{
            Vars.player.team().data().plans.clear();
            localUnit.clearBuilding();

            // Local player already has their own router plan at (10, 3) -> must not be clobbered by teammate ghost
            localUnit.addBuild(new mindustry.entities.units.BuildPlan(10, 3, 0, Blocks.router));
            // Dead building ghost at (11, 3) -> must win over teammate ghost at same tile
            Vars.player.team().data().plans.addFirst(new mindustry.game.Teams.BlockPlan(11, 3, (short)0, Blocks.duo, null));

            // Teammate ghost preview plans (mix of safe, synced-config, unsafe-config, and overlapping)
            var allyConveyor = new mindustry.entities.units.BuildPlan(3, 3, 1, Blocks.conveyor);
            var allySorter = new mindustry.entities.units.BuildPlan(4, 3, 0, Blocks.sorter, Items.copper);
            var allyLight = new mindustry.entities.units.BuildPlan(5, 3, 0, Blocks.illuminator, 0x33ccffff);
            var allyProc = new mindustry.entities.units.BuildPlan(6, 3, 0, Blocks.microProcessor);
            var allyBridge = new mindustry.entities.units.BuildPlan(7, 3, 0, Blocks.itemBridge);
            var allyMsg = new mindustry.entities.units.BuildPlan(8, 3, 0, Blocks.message);
            var allyNode = new mindustry.entities.units.BuildPlan(9, 3, 0, Blocks.powerNode);
            var allyOverlapLocal = new mindustry.entities.units.BuildPlan(10, 3, 0, Blocks.conveyor);
            var allyOverlapDead = new mindustry.entities.units.BuildPlan(11, 3, 0, Blocks.conveyor);
            ally.previewPlansCurrent.addAll(
                allyConveyor, allySorter, allyLight,
                allyProc, allyBridge, allyMsg, allyNode,
                allyOverlapLocal, allyOverlapDead
            );

            // Enemy ghost preview plan at (3, 5) -> must never be assisted
            enemy.previewPlansCurrent.add(new mindustry.entities.units.BuildPlan(3, 5, 0, Blocks.conveyor));

            mindustry.input.InputHandler handler = new mindustry.input.DesktopInput(){
                @Override public void reset(){
                    if(Vars.player != null) super.reset();
                }
            };
            handler.rebuildArea(2, 2, 12, 6);

            // Verify safe teammate ghosts queued as independent copies with exact rotation & config
            var qConv = findQueuedPlan(localUnit, 3, 3);
            assertNotNull(qConv, "Safe teammate conveyor ghost must be queued");
            assertNotSame(allyConveyor, qConv, "Queued plan must be a fresh copy, not shared with preview list");
            assertEquals(Blocks.conveyor, qConv.block);
            assertEquals(1, qConv.rotation);

            var qSorter = findQueuedPlan(localUnit, 4, 3);
            assertNotNull(qSorter, "Safe teammate sorter ghost must be queued");
            assertEquals(Blocks.sorter, qSorter.block);
            assertEquals(Items.copper, qSorter.config);

            var qLight = findQueuedPlan(localUnit, 5, 3);
            assertNotNull(qLight, "Safe teammate illuminator ghost must be queued");
            assertEquals(Blocks.illuminator, qLight.block);
            assertEquals(0x33ccffff, qLight.config);

            // Verify unsynced-config blocks were cleanly skipped
            assertNull(findQueuedPlan(localUnit, 6, 3), "Teammate processor ghost must be skipped to preserve code");
            assertNull(findQueuedPlan(localUnit, 7, 3), "Teammate bridge ghost must be skipped to preserve link");
            assertNull(findQueuedPlan(localUnit, 8, 3), "Teammate message ghost must be skipped to preserve text");
            assertNull(findQueuedPlan(localUnit, 9, 3), "Teammate power node ghost must be skipped to preserve custom links");

            // Verify local player's own plan & dead-building ghost took priority
            var qLocal = findQueuedPlan(localUnit, 10, 3);
            assertNotNull(qLocal);
            assertEquals(Blocks.router, qLocal.block, "Teammate ghost must not overwrite local player's own queued plan");

            var qDead = findQueuedPlan(localUnit, 11, 3);
            assertNotNull(qDead);
            assertEquals(Blocks.duo, qDead.block, "Dead-building ghost must take priority over teammate preview ghost");

            // Verify enemy ghost was ignored
            assertNull(findQueuedPlan(localUnit, 3, 5), "Enemy ghost plan must never be assisted");

            // 3. Verify single-tile B-tap works on a single teammate ghost
            localUnit.clearBuilding();
            handler.rebuildArea(4, 3, 4, 3);
            var qTap = findQueuedPlan(localUnit, 4, 3);
            assertNotNull(qTap, "Single-tile rebuild tap must assist a single teammate ghost");
            assertEquals(Blocks.sorter, qTap.block);
            assertEquals(Items.copper, qTap.config);
        }finally{
            Vars.player.team().data().plans.clear();
            localUnit.remove();
            local.remove();
            ally.remove();
            enemy.remove();
            Vars.player = prevPlayer;
        }
    }

    private static mindustry.entities.units.BuildPlan findQueuedPlan(mindustry.gen.Unit unit, int x, int y){
        for(var p : unit.plans){
            if(p.x == x && p.y == y) return p;
        }
        return null;
    }

    @Test
    void testModHudReflowGrowsTallerWithoutAddingScrollbars(){
        assertTrue(mindustry.ui.sidebar.ModHudReflow.isAvailable());
        try{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            var reflow = new mindustry.ui.sidebar.ModHudReflow();

            // 1. Fixed-height non-scrolling container wrapping an 8x50px horizontal toolbar (400x40 -> wraps to 250x80)
            var outer = new arc.scene.ui.layout.Table();
            var toolbar = new arc.scene.ui.layout.Table();
            for(int i = 0; i < 8; i++){
                toolbar.add(new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle())).size(50f, 40f);
            }
            outer.add(toolbar).width(400f).height(40f);
            outer.pack();
            assertEquals(400f, outer.getPrefWidth(), 2f);
            assertEquals(40f, outer.getPrefHeight(), 2f);

            assertTrue(reflow.sync(outer, 260f));
            outer.pack();
            assertTrue(outer.getPrefWidth() <= 262f, "Reflowed container must fit 260px width");
            assertEquals(80f, outer.getPrefHeight(), 2f, "Non-scrolling container must grow taller to show wrapped rows instead of clipping");
            assertEquals(1, reflow.stats().containerHeightsRelaxed);

            reflow.restoreAll();
            outer.pack();
            assertEquals(400f, outer.getPrefWidth(), 2f);
            assertEquals(40f, outer.getPrefHeight(), 2f, "restoreAll must restore original fixed height");

            // 2. Container that ALREADY owns an internal ScrollPane must keep its scroll height cap intact
            var scrollOuter = new arc.scene.ui.layout.Table();
            var scrollHolder = new arc.scene.ui.layout.Table();
            var longList = new arc.scene.ui.layout.Table();
            for(int i = 0; i < 20; i++){
                longList.add(new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle())).size(40f, 40f);
                if((i + 1) % 8 == 0) longList.row();
            }
            scrollHolder.add(new arc.scene.ui.ScrollPane(longList, new arc.scene.ui.ScrollPane.ScrollPaneStyle())).grow();
            scrollOuter.add(scrollHolder).width(340f).height(120f);
            scrollOuter.pack();
            assertEquals(120f, scrollOuter.getPrefHeight(), 2f);

            reflow.sync(scrollOuter, 260f);
            scrollOuter.pack();
            assertEquals(120f, scrollOuter.getPrefHeight(), 2f, "Container that already has a ScrollPane must preserve its existing scroll height");
            assertEquals(0, reflow.stats().containerHeightsRelaxed);

            // 3. Mod tab outer ScrollPane has no visible scrollbar knobs and disables scrolling when content fits
            var hud = new arc.scene.ui.layout.WidgetGroup();
            hud.setSize(1280f, 720f);
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(hud);

            var panel = new arc.scene.ui.layout.Table();
            panel.name = "compact-bar";
            panel.add(new arc.scene.Element()).size(200f, 120f);
            panel.pack();
            hud.addChild(panel);

            var detected = mindustry.ui.sidebar.ModHudMerger.detectPanels(hud, null, true);
            assertEquals(1, detected.size);
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(detected.first()));

            String tid = mindustry.ui.sidebar.ModHudMerger.getToolIdForPanel(detected.first().key);
            var tool = mindustry.ui.sidebar.SidebarTools.get(tid);
            assertNotNull(tool);
            var page = new arc.scene.ui.layout.Table();
            tool.pageBuilder.get(page, new mindustry.ui.sidebar.SidebarToolContext(){
                @Override public String id(){ return tid; }
                @Override public boolean isExpanded(){ return true; }
                @Override public boolean isActive(){ return true; }
                @Override public boolean isVisibleInDrawer(){ return true; }
                @Override public void open(boolean focusInput){}
                @Override public void close(){}
                @Override public void setPinned(boolean pinned){}
                @Override public boolean isPinned(){ return false; }
                @Override public void focusField(arc.scene.ui.TextField field){}
                @Override public void blurInputs(){}
                @Override public void snapScrollBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void scrollToBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void guardScrollFocus(arc.scene.ui.ScrollPane pane){}
                @Override public void refreshHeader(){}
                @Override public void refreshPills(){}
                @Override public mindustry.core.SidebarAlerts alerts(){ return null; }
            });

            arc.scene.ui.ScrollPane foundPane = findFirstScrollPane(page);
            assertNotNull(foundPane);
            assertNull(foundPane.getStyle().vScrollKnob, "Mod tab must not draw a redundant vertical scrollbar knob");
            assertNull(foundPane.getStyle().hScrollKnob, "Mod tab must not draw a redundant horizontal scrollbar knob");

            // Simulate drawer size 280x500 -> 200x120 panel fits comfortably, so both scroll axes stay disabled
            foundPane.setSize(280f, 500f);
            foundPane.act(0.016f);
            assertTrue(foundPane.isScrollingDisabledX(), "X scroll must stay disabled when panel fits drawer width");
            assertTrue(foundPane.isScrollingDisabledY(), "Y scroll must stay disabled when panel fits drawer height");

            // Simulate tiny drawer height 80px -> Y scroll automatically enables so panel remains reachable
            foundPane.setSize(280f, 80f);
            foundPane.act(0.016f);
            assertTrue(foundPane.isScrollingDisabledX());
            assertFalse(foundPane.isScrollingDisabledY(), "Y scroll must enable only when content genuinely exceeds drawer height");
        }finally{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    private static arc.scene.ui.ScrollPane findFirstScrollPane(arc.scene.Element el){
        if(el instanceof arc.scene.ui.ScrollPane sp) return sp;
        if(el instanceof arc.scene.Group g){
            for(var c : g.getChildren()){
                var found = findFirstScrollPane(c);
                if(found != null) return found;
            }
        }
        return null;
    }

    @Test
    void testModHudReflowCoreInfoNoScrollListModeAndCleanTabs(){
        assertTrue(mindustry.ui.sidebar.ModHudReflow.isAvailable());
        try{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            var reflow = new mindustry.ui.sidebar.ModHudReflow();

            // 1. Exact MI2U CoreInfo scenario: 16 items (4 cols x 4 rows of 80x32 = 320x128) inside ScrollPane maxHeight(150)
            //    Before reflow: 128 <= 150 (NOT scrolling).
            //    In Reflow (260px): wraps to 3 cols x 6 rows (192px > 150) -> MUST relax maxHeight to grow to 192px with NO scroll box!
            var coreOuter = new arc.scene.ui.layout.Table();
            var iut = new arc.scene.ui.layout.Table();
            for(int i = 0; i < 16; i++){
                var s = new arc.scene.ui.layout.Stack();
                s.add(new arc.scene.Element(){
                    @Override public float getPrefWidth(){ return 80f; }
                    @Override public float getPrefHeight(){ return 32f; }
                });
                iut.add(s).width(80f).height(32f);
                if((i + 1) % 4 == 0) iut.row();
            }
            var corePane = new arc.scene.ui.ScrollPane(iut, new arc.scene.ui.ScrollPane.ScrollPaneStyle());
            coreOuter.add(corePane).minWidth(100f).maxHeight(150f);
            coreOuter.pack();
            assertEquals(320f, iut.getPrefWidth(), 2f);
            assertEquals(128f, coreOuter.getPrefHeight(), 2f);

            assertTrue(reflow.sync(coreOuter, 260f));
            coreOuter.pack();
            assertEquals(3, iut.getColumns(), "4-col CoreInfo grid must wrap to 3 cols inside 260px");
            assertEquals(6, iut.getRows(), "16 items at 3 cols must take 6 rows");
            assertEquals(192f, coreOuter.getPrefHeight(), 3f, "CoreInfo item ScrollPane that fit before reflow must expand taller to 192px instead of creating a scroll box");
            assertEquals(1, reflow.stats().containerHeightsRelaxed);

            // Idle re-sync must do zero thrashing
            assertFalse(reflow.sync(coreOuter, 260f), "Repeated sync with unchanged layout must not thrash");

            reflow.restoreAll();
            coreOuter.pack();
            assertEquals(4, iut.getColumns());
            assertEquals(128f, coreOuter.getPrefHeight(), 2f);

            // 2. Solo tall already-scrolling panel (Emojis): 12 rows (480px) inside 200px ScrollPane -> expands to soloFillHeight=500px!
            var emojiOuter = new arc.scene.ui.layout.Table();
            var emojiInner = new arc.scene.ui.layout.Table();
            var emojiGrid = new arc.scene.ui.layout.Table();
            for(int i = 0; i < 48; i++){
                emojiGrid.add(new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle())).size(40f, 40f);
                if((i + 1) % 8 == 0) emojiGrid.row();
            }
            emojiInner.add(new arc.scene.ui.ScrollPane(emojiGrid, new arc.scene.ui.ScrollPane.ScrollPaneStyle())).grow();
            emojiOuter.add(emojiInner).width(340f).height(200f);
            emojiOuter.pack();
            assertEquals(200f, emojiOuter.getPrefHeight(), 2f);

            assertTrue(reflow.sync(emojiOuter, 260f, 500f));
            emojiOuter.pack();
            assertTrue(emojiOuter.getPrefHeight() >= 480f, "Already-scrolling solo tab must expand to fill soloFillHeight (500px)");
            assertEquals(1, reflow.stats().scrollHeightsExpanded);

            reflow.restoreAll();
            emojiOuter.pack();
            assertEquals(200f, emojiOuter.getPrefHeight(), 2f, "restoreAll must restore solo tall scroll height");

            // 3. EmojiMindow List Mode: [WideButton(320f)][IconButton(40f)] must clamp wide button so nothing clips off-screen
            var listTbl = new arc.scene.ui.layout.Table();
            for(int r = 0; r < 3; r++){
                listTbl.add(new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle())).width(320f).height(36f);
                listTbl.add(new arc.scene.ui.Button(new arc.scene.ui.Button.ButtonStyle())).size(40f, 36f);
                listTbl.row();
            }
            listTbl.pack();
            assertEquals(360f, listTbl.getPrefWidth(), 2f);

            assertTrue(reflow.sync(listTbl, 260f));
            listTbl.pack();
            assertTrue(listTbl.getPrefWidth() <= 262f, "List Mode wide buttons must clamp so full row fits inside 260px");

            // 4. Table built without trailing .row() must never thrash on repeated sync()
            var noRowTbl = new arc.scene.ui.layout.Table();
            noRowTbl.add(new arc.scene.Element()).size(60f, 30f);
            noRowTbl.add(new arc.scene.Element()).size(60f, 30f);
            // Notice: intentionally no trailing .row()!
            reflow.sync(noRowTbl, 260f);
            noRowTbl.pack();
            assertFalse(reflow.sync(noRowTbl, 260f), "Table built without trailing .row() must not thrash after pack()");

            // 5. Clean zero-button mod tabs + getTabGroupSummaries() API for Visual Manage Sidebar
            var hud = new arc.scene.ui.layout.WidgetGroup();
            hud.setSize(1280f, 720f);
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(hud);

            var p1 = new arc.scene.ui.layout.Table(); p1.name = "mod-a"; p1.add(new arc.scene.Element()).size(180f, 80f); p1.pack(); hud.addChild(p1);
            var p2 = new arc.scene.ui.layout.Table(); p2.name = "mod-b"; p2.add(new arc.scene.Element()).size(180f, 90f); p2.pack(); hud.addChild(p2);

            var det = mindustry.ui.sidebar.ModHudMerger.detectPanels(hud, null, true);
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(det.get(0)));
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(det.get(1)));

            var summaries = mindustry.ui.sidebar.ModHudMerger.getTabGroupSummaries();
            assertEquals(1, summaries.size, "Two compact panels must stack in 1 group summary");
            assertEquals(2, summaries.first().panels.size);

            var tool = mindustry.ui.sidebar.SidebarTools.get(summaries.first().toolId);
            assertNotNull(tool);
            assertNull(tool.headerActionsBuilder, "Live mod tabs must have zero management buttons in the top nameplate");
        }finally{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testModHudNestedScrollIsolationAndPreviewRailOrder(){
        try{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            // 1. Nested scroll isolation: wheel inside inner mod ScrollPane must NOT scroll outer mod tab ScrollPane!
            var hud = new arc.scene.ui.layout.WidgetGroup();
            hud.setSize(1280f, 720f);
            mindustry.ui.sidebar.ModHudMerger.snapshotBuiltIns(hud);

            var innerList = new arc.scene.ui.layout.Table();
            for(int i = 0; i < 20; i++){
                innerList.add(new arc.scene.Element()).size(180f, 30f).row();
            }
            innerList.pack();
            var innerPane = new arc.scene.ui.ScrollPane(innerList, new arc.scene.ui.ScrollPane.ScrollPaneStyle());
            innerPane.setScrollingDisabled(true, false);

            var nonScrollHeader = new arc.scene.Element();
            var modPanel = new arc.scene.ui.layout.Table();
            modPanel.name = "scroll-mod";
            modPanel.add(nonScrollHeader).size(200f, 180f).row();
            modPanel.add(innerPane).size(200f, 160f).row();
            modPanel.add(new arc.scene.Element()).size(200f, 220f);
            modPanel.pack();
            hud.addChild(modPanel);

            var detected = mindustry.ui.sidebar.ModHudMerger.detectPanels(hud, null, true);
            assertEquals(1, detected.size);
            assertTrue(mindustry.ui.sidebar.ModHudMerger.dock(detected.first()));

            String tid = mindustry.ui.sidebar.ModHudMerger.getToolIdForPanel(detected.first().key);
            var tool = mindustry.ui.sidebar.SidebarTools.get(tid);
            assertNotNull(tool);

            var page = new arc.scene.ui.layout.Table();
            tool.pageBuilder.get(page, new mindustry.ui.sidebar.SidebarToolContext(){
                @Override public String id(){ return tid; }
                @Override public boolean isExpanded(){ return true; }
                @Override public boolean isActive(){ return true; }
                @Override public boolean isVisibleInDrawer(){ return true; }
                @Override public void open(boolean focusInput){}
                @Override public void close(){}
                @Override public void setPinned(boolean pinned){}
                @Override public boolean isPinned(){ return false; }
                @Override public void focusField(arc.scene.ui.TextField field){}
                @Override public void blurInputs(){}
                @Override public void snapScrollBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void scrollToBottom(arc.scene.ui.ScrollPane pane){}
                @Override public void guardScrollFocus(arc.scene.ui.ScrollPane pane){}
                @Override public void refreshHeader(){}
                @Override public void refreshPills(){}
                @Override public mindustry.core.SidebarAlerts alerts(){ return null; }
            });

            var outerPane = findFirstScrollPane(page);
            assertNotNull(outerPane);
            // Lay out outer pane at 260x220 so BOTH outerPane (560px content) AND innerPane (600px content in 160px box) overflow!
            page.setSize(280f, 300f);
            page.validate();
            outerPane.setSize(260f, 220f);
            outerPane.act(0.016f);
            outerPane.layout();
            innerPane.setSize(200f, 160f);
            innerPane.layout();

            assertTrue(outerPane.getMaxY() > 100f, "Outer pane must be scrollable for this test");
            assertTrue(innerPane.getMaxY() > 200f, "Inner mod pane must be scrollable for this test");
            assertEquals(0f, outerPane.getScrollY(), 0.01f);
            assertEquals(0f, innerPane.getScrollY(), 0.01f);

            // Fire wheel event on innerPane -> ONLY innerPane scrolls; outerPane stays at 0!
            var innerWheel = new arc.scene.event.InputEvent();
            innerWheel.type = arc.scene.event.InputEvent.InputEventType.scrolled;
            innerWheel.scrollAmountY = 1f;
            innerPane.fire(innerWheel);

            assertTrue(innerPane.getScrollY() > 0f, "Inner mod ScrollPane must scroll on wheel");
            assertEquals(0f, outerPane.getScrollY(), 0.01f, "Outer sidebar page must NOT scroll when scrolling inside inner mod ScrollPane");
            assertTrue(innerWheel.stopped, "Inner wheel event must stop bubbling at DockedHostGroup boundary");

            // Fire wheel event on non-scrolling header area inside modPanel -> bubbles cleanly and scrolls outerPane!
            var outerWheel = new arc.scene.event.InputEvent();
            outerWheel.type = arc.scene.event.InputEvent.InputEventType.scrolled;
            outerWheel.scrollAmountY = 1f;
            nonScrollHeader.fire(outerWheel);

            assertTrue(outerPane.getScrollY() > 0f, "Wheel over non-scrolling mod area must still scroll outer sidebar page");

            // 2. Preview rail order must match LeftSidebarFragment 1-to-1 (exclude showInRail=false Schematics & respect reorder!)
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();

            var tChat = new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_CHAT).title("Chat").order(10);
            tChat.builtIn = true; tChat.core = true;
            var tWatch = new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_ALERTS).title("Watcher").order(20);
            tWatch.builtIn = true; tWatch.core = true;
            var tSchem = new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_SCHEMATICS).title("Schematics").order(60);
            tSchem.builtIn = true; tSchem.showInRail = false;
            var tMod = new mindustry.ui.sidebar.SidebarTool("modhud.test").title("ModA").order(200);
            mindustry.ui.sidebar.SidebarTools.register(tChat);
            mindustry.ui.sidebar.SidebarTools.register(tWatch);
            mindustry.ui.sidebar.SidebarTools.register(tSchem);
            mindustry.ui.sidebar.SidebarTools.register(tMod);

            var topIds = mindustry.ui.sidebar.SidebarToolsManageDialog.computeTopRailToolIds();
            assertEquals(3, topIds.size, "Top preview rail must exclude showInRail=false Schematics");
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CHAT, topIds.get(0));
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, topIds.get(1));
            assertEquals("modhud.test", topIds.get(2));

            // Reorder via reorderRailTool (top-rail indices only, unaffected by showInRail=false Schematics) -> preview rail order updates 1-to-1!
            assertTrue(mindustry.ui.sidebar.SidebarTools.reorderRailTool("modhud.test", 0));
            var reorderedIds = mindustry.ui.sidebar.SidebarToolsManageDialog.computeTopRailToolIds();
            assertEquals("modhud.test", reorderedIds.get(0));
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CHAT, reorderedIds.get(1));
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, reorderedIds.get(2));

            assertTrue(mindustry.ui.sidebar.SidebarTools.reorderRailTool(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, 1));
            var reordered2 = mindustry.ui.sidebar.SidebarToolsManageDialog.computeTopRailToolIds();
            assertEquals("modhud.test", reordered2.get(0));
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, reordered2.get(1));
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CHAT, reordered2.get(2));
        }finally{
            mindustry.ui.sidebar.ModHudMerger.resetAllForTests();
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testCrossTickTimeSlicedPacerAndRenderInterpolator(){
        int prevCap = mindustry.core.ForkQoL.simTickCap;
        try{
            var pacer = new mindustry.core.SimTickPacer();

            // 1. Default Uncapped (0) -> completely inert, vanilla 1:1, HUD string unchanged
            mindustry.core.ForkQoL.simTickCap = mindustry.core.SimTickPacer.TPS_UNCAPPED;
            assertFalse(pacer.isCapped());
            assertEquals("144 FPS", pacer.formatHudFps("144 FPS"));
            assertEquals(1f, pacer.computeRenderAlpha(1_000_000_000L), 0.001f);

            int[] completed = {0};
            int[] stage = {0};
            mindustry.core.SimTickPacer.TickStepper mockStepper = new mindustry.core.SimTickPacer.TickStepper(){
                @Override
                public boolean stepSlice(float simDelta60, long budgetNs, boolean finishNow, boolean allowCommit){
                    if(finishNow){
                        stage[0] = 0;
                        return true;
                    }
                    stage[0]++;
                    if(stage[0] >= 3){
                        if(!allowCommit) return false;
                        stage[0] = 0;
                        return true;
                    }
                    return false;
                }

                @Override
                public void onTickCompleted(float simDelta60){
                    completed[0]++;
                }
            };

            long clockNs = 10_000_000_000L;
            for(int f = 0; f < 5; f++){
                clockNs += 6_944_444L; // 144 Hz
                assertTrue(pacer.updateFrame(clockNs, 60f / 144f, mockStepper), "Uncapped must complete 1 tick every frame");
            }
            assertEquals(5, completed[0]);
            assertFalse(pacer.isSlicingActive());

            // 2. Capped at 60 TPS on 240 Hz (4.167ms/frame) with fast draw (2ms) & light sim (<1ms) -> slicing engages & holds ~60 TPS with <= 1 tick/frame!
            pacer.reset();
            completed[0] = 0;
            stage[0] = 0;
            mindustry.core.ForkQoL.simTickCap = 60;
            assertTrue(pacer.isCapped());

            long frameStep240 = 4_166_667L; // 240 Hz
            for(int f = 0; f < 240; f++){
                pacer.recordDrawTimeNs(2_000_000L);
                clockNs += frameStep240;
                int before = completed[0];
                pacer.updateFrame(clockNs, 0.25f, mockStepper);
                int deltaTicks = completed[0] - before;
                assertTrue(deltaTicks <= 1, "Strict FPS >= TPS invariant: never more than 1 completed tick per rendered frame");
            }
            assertTrue(pacer.isSlicingActive(), "Slicing must activate on 240 Hz with 60 TPS cap and fast draw/sim");
            assertTrue(completed[0] >= 55 && completed[0] <= 66,
                "240 frames at 60 TPS cap must complete ~60 ticks (got " + completed[0] + ")");
            assertTrue(pacer.formatHudFps("240 FPS").toString().contains("TPS"), "Capped HUD FPS must append live TPS readout");

            // 3. Deferred mid-slice action runs atomically when in-flight tick completes (zero click FPS dip!)
            boolean[] deferredRan = {false};
            // Ensure a tick is in flight
            for(int f = 0; f < 10 && !pacer.isTickInFlight(); f++){
                pacer.recordDrawTimeNs(2_000_000L);
                clockNs += frameStep240;
                pacer.updateFrame(clockNs, 0.25f, mockStepper);
            }
            assertTrue(pacer.isTickInFlight(), "Expected a tick to be mid-slice across 240Hz frames");
            pacer.deferOrRun(() -> deferredRan[0] = true);
            assertFalse(deferredRan[0], "Action submitted mid-slice must defer until tick completion");
            pacer.flushInFlight();
            assertTrue(deferredRan[0], "flushInFlight must complete the tick and drain deferred actions");
            assertFalse(pacer.isTickInFlight());

            // 4. Heavy draw/sim exceeding strict >= 60 TPS floor -> automatically falls back to vanilla 1:1!
            for(int f = 0; f < 20; f++){
                pacer.recordDrawTimeNs(12_000_000L); // 2 * 12ms = 24ms > 16.67ms -> cannot fit 2 draws per tick!
                clockNs += 18_000_000L; // ~55 FPS
                pacer.updateFrame(clockNs, 1.08f, mockStepper);
            }
            assertFalse(pacer.isSlicingActive(), "Strict >= 60 TPS floor must drop cleanly to vanilla 1:1 when too heavy");
            assertEquals(1f, pacer.computeRenderAlpha(clockNs), 0.001f);

            // 5. RenderInterpolator: smooth unit/mount/bullet/turret/time blend, shortest-angle wrap, exact restore, and teleport snap!
            var interp = new mindustry.core.RenderInterpolator();
            assertEquals(0f, mindustry.core.RenderInterpolator.slerpAngle(350f, 10f, 0.5f), 0.01f, "Shortest-angle slerp must wrap through 0°");
            assertEquals(0f, mindustry.core.RenderInterpolator.slerpAngle(710f, -350f, 0.5f), 0.01f, "slerpAngle must handle negative and >360° angles");

            var u = UnitTypes.dagger.create(Team.sharded);
            u.set(100f, 200f);
            u.rotation = 350f;
            if(u.mounts != null && u.mounts.length > 0) u.mounts[0].rotation = 350f;
            u.add();

            var b = UnitTypes.dagger.weapons.first().bullet.create(u, Team.sharded, 50f, 60f, 0f);
            b.rotation(350f);

            arc.util.Time.time = 100f;
            interp.captureCompletedTick(100f);

            // Advance to Completed Tick 2
            u.set(120f, 240f);
            u.rotation = 10f;
            if(u.mounts != null && u.mounts.length > 0) u.mounts[0].rotation = 10f;
            b.set(70f, 80f);
            b.rotation(10f);
            arc.util.Time.time = 101f;
            interp.captureCompletedTick(101f);

            // Simulate Tick 3 already mutating live unit halfway mid-slice!
            u.set(130f, 260f);
            u.rotation = 20f;
            arc.util.Time.time = 102f;

            // Camera follow helper resolves Tick 1 -> Tick 2 midpoint cleanly despite live Tick 3 mutation!
            var camPos = new arc.math.geom.Vec2();
            assertTrue(interp.resolveInterpolatedUnitPos(u, 0.5f, camPos));
            assertEquals(110f, camPos.x, 0.01f);
            assertEquals(220f, camPos.y, 0.01f);

            // beginRender(0.5f) swaps live values to exact Tick 1 -> Tick 2 midpoint; endRender() restores Tick 3 live values bit-exactly!
            interp.beginRender(0.5f);
            assertEquals(110f, u.x, 0.01f);
            assertEquals(220f, u.y, 0.01f);
            assertEquals(0f, u.rotation, 0.05f);
            if(u.mounts != null && u.mounts.length > 0) assertEquals(0f, u.mounts[0].rotation, 0.05f);
            assertEquals(60f, b.x, 0.01f);
            assertEquals(70f, b.y, 0.01f);
            assertEquals(100.5f, arc.util.Time.time, 0.01f);

            interp.endRender();
            assertEquals(130f, u.x, 0.001f, "endRender must restore exact live Tick 3 X");
            assertEquals(260f, u.y, 0.001f, "endRender must restore exact live Tick 3 Y");
            assertEquals(20f, u.rotation, 0.001f, "endRender must restore exact live Tick 3 rotation");
            assertEquals(102f, arc.util.Time.time, 0.001f, "endRender must restore exact live Time.time");

            // Teleport guard: 300px jump in 1 tick must snap (no streaking across map!)
            u.set(430f, 560f);
            interp.captureCompletedTick(102f);
            interp.beginRender(0.5f);
            assertEquals(430f, u.x, 0.01f, "Teleported unit must snap cleanly without streaking");
            assertEquals(560f, u.y, 0.01f);
            interp.endRender();

            // 6. Slider range 60..240 + Uncapped (255) & legacy v1 uncapped (135) migration
            Core.settings.put("qol.simtickcap.v2", false);
            Core.settings.put("qol.simtickcap", 135);
            mindustry.core.ForkQoL.syncFromSettings();
            assertEquals(mindustry.core.SimTickPacer.TPS_UNCAPPED, mindustry.core.ForkQoL.simTickCap,
                "Legacy v1 uncapped sentinel (135) must migrate cleanly to Uncapped");
            assertEquals(mindustry.core.SimTickPacer.SLIDER_UNCAPPED_VALUE, Core.settings.getInt("qol.simtickcap", -1));

            // Subsequent explicit 135 TPS or 240 TPS selection must stay capped (up to 240)
            Core.settings.put("qol.simtickcap", 135);
            mindustry.core.ForkQoL.syncFromSettings();
            assertEquals(135, mindustry.core.ForkQoL.simTickCap);

            Core.settings.put("qol.simtickcap", 240);
            mindustry.core.ForkQoL.syncFromSettings();
            assertEquals(240, mindustry.core.ForkQoL.simTickCap);

            Core.settings.put("qol.simtickcap", mindustry.core.SimTickPacer.SLIDER_UNCAPPED_VALUE);
            mindustry.core.ForkQoL.syncFromSettings();
            assertEquals(mindustry.core.SimTickPacer.TPS_UNCAPPED, mindustry.core.ForkQoL.simTickCap);

            // 7. Windows dGPU DWM-composited borderless fullscreen smart-edge selection (zero multi-monitor bleed)
            assertArrayEquals(new int[]{0, 0, 2560, 1441},
                mindustry.core.ForkQoL.computeDwmBorderlessRect(0, new int[][]{{0, 0, 2560, 1440}}));
            assertArrayEquals(new int[]{0, -1, 2560, 1441},
                mindustry.core.ForkQoL.computeDwmBorderlessRect(0, new int[][]{{0, 0, 2560, 1440}, {0, 1440, 2560, 1440}}));
            assertArrayEquals(new int[]{0, 0, 2561, 1440},
                mindustry.core.ForkQoL.computeDwmBorderlessRect(0, new int[][]{{0, 0, 2560, 1440}, {0, 1440, 2560, 1440}, {0, -1440, 2560, 1440}}));
            assertArrayEquals(new int[]{-1, 0, 2561, 1440},
                mindustry.core.ForkQoL.computeDwmBorderlessRect(0, new int[][]{{0, 0, 2560, 1440}, {0, 1440, 2560, 1440}, {0, -1440, 2560, 1440}, {2560, 0, 1920, 1080}}));

            b.remove();
            u.remove();
            interp.reset();
        }finally{
            mindustry.core.ForkQoL.simTickCap = prevCap;
            Core.settings.put("qol.simtickcap", mindustry.core.SimTickPacer.SLIDER_UNCAPPED_VALUE);
        }
    }

    @Test
    void testRainbowStickerHuesSchematicBreakdownBloomResAndZoomLod(){
        int prevBloomRes = mindustry.core.ForkQoL.bloomResolution;
        boolean prevZoomLod = mindustry.core.ForkQoL.zoomLod;
        try{
            // 1. Rainbow Sticker Largest-Gap Hue Allocator (existing hues never shift; freed gap is reclaimed!)
            var hues = new arc.struct.FloatSeq();
            float h0 = mindustry.ui.sidebar.StickersPanel.pickNextHue(hues);
            hues.add(h0);
            float h1 = mindustry.ui.sidebar.StickersPanel.pickNextHue(hues);
            assertEquals(180f, Math.abs(h1 - h0), 0.1f, "2nd sticker hue must be exact opposite on 360° wheel");
            hues.add(h1);
            float h2 = mindustry.ui.sidebar.StickersPanel.pickNextHue(hues);
            hues.add(h2);
            float h3 = mindustry.ui.sidebar.StickersPanel.pickNextHue(hues);
            hues.add(h3);
            // Delete h1 (opposite of h0) -> largest gap becomes [h0..h2] or [h2..h3] centered on h1, reclaiming h1!
            hues.removeValue(h1);
            float reclaimed = mindustry.ui.sidebar.StickersPanel.pickNextHue(hues);
            assertEquals(h1, reclaimed, 0.5f, "Removing a sticker must let the next pin reclaim the exact largest empty arc");

            var cBlue = mindustry.ui.sidebar.StickersPanel.hueToColor(240f, new arc.graphics.Color());
            assertTrue(cBlue.r > 0.2f && cBlue.b > 0.9f, "Blue hues must be lifted for dark-background readability");

            // 2. SchematicBreakdown: building counts, material costs, net power, and item/liquid rates
            var plans = new arc.struct.Seq<mindustry.entities.units.BuildPlan>();
            plans.add(new mindustry.entities.units.BuildPlan(0, 0, 0, Blocks.siliconCrucible));
            plans.add(new mindustry.entities.units.BuildPlan(4, 0, 0, Blocks.siliconCrucible));
            plans.add(new mindustry.entities.units.BuildPlan(8, 0, 0, Blocks.titaniumConveyor));
            plans.add(new mindustry.entities.units.BuildPlan(9, 0, 0, Blocks.titaniumConveyor));
            plans.add(new mindustry.entities.units.BuildPlan(10, 0, 0, Blocks.titaniumConveyor));
            plans.add(new mindustry.entities.units.BuildPlan(12, 0, 0, Blocks.impactReactor));

            var bd = mindustry.ui.SchematicBreakdown.fromPlans(plans);
            assertEquals(6, bd.totalBuildings);
            assertEquals(3, bd.buildings.size);
            // Impact Reactor has highest unit cost weight, so it sorts first
            assertEquals(Blocks.impactReactor, bd.buildings.get(0).block);
            assertEquals(1, bd.buildings.get(0).count);
            assertTrue(bd.powerProductionPerSec > 0f && bd.powerConsumptionPerSec > 0f);
            assertTrue(bd.netPowerPerSec() > 0f, "Impact Reactor + 2 Silicon Crucibles must have positive net power");
            assertTrue(bd.costs.contains(s -> s.item == Items.silicon && s.amount > 0));
            assertTrue(bd.itemRates.contains(r -> r.content == Items.silicon && r.perSecond > 0f), "Silicon Crucible must report positive Silicon/s");
            assertTrue(bd.liquidRates.contains(r -> r.content == Liquids.cryofluid && r.perSecond < 0f), "Impact Reactor must report negative Cryofluid/s");

            // Landing Pad uses a per-pod batch liquid cost (1500 water per landing, update=false) — must NOT report -90,000/s water;
            // Thorium Reactor (NuclearReactor, update=false per-tick coolant) must still report negative cryofluid/s.
            Seq<mindustry.entities.units.BuildPlan> padPlans = new Seq<>();
            padPlans.add(new mindustry.entities.units.BuildPlan(0, 0, 0, Blocks.landingPad));
            var padBd = mindustry.ui.SchematicBreakdown.fromPlans(padPlans);
            assertEquals(1, padBd.totalBuildings);
            assertTrue(padBd.liquidRates.isEmpty(), "Landing Pad batch liquid cost must not be treated as a per-tick -90,000/s stream");

            Seq<mindustry.entities.units.BuildPlan> reactorPlans = new Seq<>();
            reactorPlans.add(new mindustry.entities.units.BuildPlan(0, 0, 0, Blocks.thoriumReactor));
            var reactorBd = mindustry.ui.SchematicBreakdown.fromPlans(reactorPlans);
            assertTrue(reactorBd.liquidRates.contains(r -> r.content == Liquids.cryofluid && r.perSecond < 0f && r.perSecond > -10f),
                "Thorium Reactor must still report its continuous cryofluid cooling rate");

            // 3. Bloom Resolution 3-way divisor (default Full = 1, Half = 2, Quarter = 4)
            mindustry.core.ForkQoL.bloomResolution = mindustry.core.ForkQoL.BLOOM_RES_FULL;
            assertEquals(1, mindustry.core.ForkQoL.bloomResolutionDivisor());
            mindustry.core.ForkQoL.bloomResolution = mindustry.core.ForkQoL.BLOOM_RES_HALF;
            assertEquals(2, mindustry.core.ForkQoL.bloomResolutionDivisor());
            mindustry.core.ForkQoL.bloomResolution = mindustry.core.ForkQoL.BLOOM_RES_QUARTER;
            assertEquals(4, mindustry.core.ForkQoL.bloomResolutionDivisor());

            // 4. Sub-Pixel Zoom LOD toggle cleanly gates Lod.l1/l2/l3
            mindustry.core.ForkQoL.zoomLod = true;
            mindustry.graphics.Lod.disable = false;
            mindustry.graphics.Lod.updateScale(0.20f);
            assertFalse(mindustry.graphics.Lod.l2, "Zoom LOD ON at 0.20 scale must cull sub-pixel L2 belt items");
            assertFalse(mindustry.graphics.Lod.l3, "Zoom LOD ON at 0.20 scale must cull sub-pixel L3 cracks/extras");

            mindustry.core.ForkQoL.zoomLod = false;
            mindustry.graphics.Lod.updateScale(0.20f);
            assertTrue(mindustry.graphics.Lod.l1 && mindustry.graphics.Lod.l2 && mindustry.graphics.Lod.l3,
                "Zoom LOD OFF must keep all LOD tiers active even at extreme zoom-out");

            // 5. TileForensics rolling history, max cap per tile, and clean reset
            mindustry.game.TileForensics.clear();
            int tilePos = arc.math.geom.Point2.pack(12, 34);
            mindustry.game.TileForensics.record(tilePos, "BuilderA", mindustry.game.TileForensics.Action.built, "Thorium Reactor", null);
            mindustry.game.TileForensics.record(tilePos, "Griefer99", mindustry.game.TileForensics.Action.configured, "Unloader", "Blast Compound");
            var hist = mindustry.game.TileForensics.getHistory(tilePos);
            assertNotNull(hist);
            assertEquals(2, hist.size);
            assertEquals("Griefer99", hist.get(0).actor, "Newest action must be first");
            assertEquals("Blast Compound", hist.get(0).detail);
            assertEquals("BuilderA", hist.get(1).actor);
            mindustry.game.TileForensics.clear();
            assertNull(mindustry.game.TileForensics.getHistory(tilePos));
        }finally{
            mindustry.core.ForkQoL.bloomResolution = prevBloomRes;
            mindustry.core.ForkQoL.zoomLod = prevZoomLod;
            mindustry.graphics.Lod.updateScale(2.0f);
        }
    }

    @Test
    public void windowsBorderlessViewportSyncDetectsStartupDesyncAndPreservesHiDpi(){
        int[] target1x = {0, 0, 2560, 1601};
        assertTrue(mindustry.core.ForkQoL.needsBorderlessRectReapply(900, 700, target1x, false, false),
            "Undersized restored drawable must trigger borderless rect reapply");
        assertTrue(mindustry.core.ForkQoL.needsBorderlessRectReapply(2560, 1504, target1x, true, false),
            "Still-maximized window must trigger borderless rect reapply");
        assertFalse(mindustry.core.ForkQoL.needsBorderlessRectReapply(2560, 1601, target1x, false, false),
            "Settled 1:1 borderless drawable should not reapply");
        assertFalse(mindustry.core.ForkQoL.needsBorderlessRectReapply(0, 0, target1x, false, true),
            "Minimized window must never be forced out of minimize");

        // 2x HiDPI borderless target (logical 1280x801, drawable 2560x1602)
        int[] target2x = {0, 0, 1280, 801};
        assertFalse(mindustry.core.ForkQoL.needsBorderlessRectReapply(2560, 1602, target2x, false, false));
        int[] syncedHiDpi = mindustry.core.ForkQoL.computeSyncedLogicalSize(2560, 1602, 900, 700, 2560, 1504, target2x);
        assertNotNull(syncedHiDpi);
        assertEquals(1280, syncedHiDpi[0]);
        assertEquals(801, syncedHiDpi[1]);

        // Non-uniform Arc startup desync (900x700 logical vs 2560x1504 backbuffer) must snap to drawable size in windowed mode
        int[] syncedDesync = mindustry.core.ForkQoL.computeSyncedLogicalSize(2560, 1504, 900, 700, 2560, 1504, null);
        assertNotNull(syncedDesync);
        assertEquals(2560, syncedDesync[0]);
        assertEquals(1504, syncedDesync[1]);

        // Uniform 2x HiDPI windowed mode preserves scale
        int[] syncedWindowedHiDpi = mindustry.core.ForkQoL.computeSyncedLogicalSize(2000, 1200, 800, 500, 1600, 1000, null);
        assertNotNull(syncedWindowedHiDpi);
        assertEquals(1000, syncedWindowedHiDpi[0]);
        assertEquals(600, syncedWindowedHiDpi[1]);

        // Minimized 0x0 drawable returns null
        assertNull(mindustry.core.ForkQoL.computeSyncedLogicalSize(0, 0, 2560, 1601, 2560, 1601, target1x));
    }

    @Test
    public void netTelemetryCoalescesMultiPacketBurstsAndTracksLossAndTps(){
        mindustry.net.NetTelemetry.reset();
        try{
            // 1. Steady 20Hz snapshots (50ms) with 3-packet UDP bursts (1-2ms apart) -> bursts coalesce cleanly, 0% loss, ~20Hz
            long t = 10_000L;
            for(int i = 0; i < 12; i++){
                mindustry.net.NetTelemetry.recordEntitySnapshot(t);
                mindustry.net.NetTelemetry.recordEntitySnapshot(t + 1L);
                mindustry.net.NetTelemetry.recordEntitySnapshot(t + 3L);
                t += 50L;
            }
            mindustry.net.NetTelemetry.recordPingSample(42L);
            mindustry.net.NetTelemetry.recordPingSample(44L);
            mindustry.net.NetTelemetry.recordStateSnapshot(60);
            mindustry.net.NetTelemetry.recordStateSnapshot(60);
            assertEquals(0f, mindustry.net.NetTelemetry.estimatedLossPct(), 0.01f);
            assertTrue(mindustry.net.NetTelemetry.snapshotHz() >= 18f && mindustry.net.NetTelemetry.snapshotHz() <= 22f,
                "Multi-packet snapshot bursts must coalesce to real ~20Hz tick rate (got " + mindustry.net.NetTelemetry.snapshotHz() + ")");
            assertEquals(mindustry.net.NetTelemetry.HealthGrade.good, mindustry.net.NetTelemetry.healthGrade());
            assertFalse(mindustry.net.NetTelemetry.hasNotableTelemetry(), "Clean connection must hide extra HUD telemetry row");
            assertEquals("", mindustry.net.NetTelemetry.formatTelemetryRowHud());
            assertFalse(mindustry.net.NetTelemetry.formatCompactPingHud(240).contains("["), "Top-right ping HUD must have no extra color tags");
            assertFalse(mindustry.net.NetTelemetry.formatCompactTpsHud(30).contains("["), "Top-right TPS HUD must have no extra color tags");

            // 2. Dropped UDP gaps register packet loss -> triggers plain-text telemetry row & server TPS dip flags serverLag
            t += 250L; // 5x normal 50ms interval -> ~4 missed snapshots
            mindustry.net.NetTelemetry.recordEntitySnapshot(t);
            assertTrue(mindustry.net.NetTelemetry.estimatedLossPct() > 5f, "Large snapshot gap must register estimated packet loss");
            assertTrue(mindustry.net.NetTelemetry.hasNotableTelemetry(), "Packet loss must activate extra HUD telemetry row");
            String telRow = mindustry.net.NetTelemetry.formatTelemetryRowHud();
            assertTrue(telRow.contains("%") && !telRow.contains("["), "Telemetry HUD row must show plain loss % without color markup: " + telRow);

            mindustry.net.NetTelemetry.recordStateSnapshot(38);
            assertEquals(38, mindustry.net.NetTelemetry.minServerTps());
            assertEquals(mindustry.net.NetTelemetry.HealthGrade.serverLag, mindustry.net.NetTelemetry.healthGrade());
            assertTrue(mindustry.net.NetTelemetry.formatPerfMetricsLine(140).contains("SRV-LAG"));
        }finally{
            mindustry.net.NetTelemetry.reset();
        }
    }

    @Test
    public void modFaultQuarantineIsolatesRepeatedErrorsLinkageErrorsAndRecoversOnRetry(){
        mindustry.mod.ModFaultQuarantine.clearAll();
        boolean prevEnabled = mindustry.core.ForkQoL.modFaultQuarantine;
        try{
            mindustry.core.ForkQoL.modFaultQuarantine = true;

            // 1. Wrapped mod event listener quarantines on 3rd strike and stops invoking delegate
            int[] calls = {0};
            arc.func.Cons<String> wrapped = mindustry.mod.ModFaultQuarantine.wrapEventListener(s -> {
                calls[0]++;
                throw new IllegalStateException("mod boom " + calls[0]);
            }, "broken-mod", "Trigger.update");

            wrapped.get("tick1");
            assertEquals(1, calls[0]);
            assertEquals(0, mindustry.mod.ModFaultQuarantine.quarantinedCount(), "1st strike should log without quarantining");

            wrapped.get("tick2");
            assertEquals(2, calls[0]);
            assertEquals(0, mindustry.mod.ModFaultQuarantine.quarantinedCount(), "2nd strike should still allow recovery");

            wrapped.get("tick3");
            assertEquals(3, calls[0]);
            assertEquals(1, mindustry.mod.ModFaultQuarantine.quarantinedCount(), "3rd strike within 5s must quarantine hook");
            assertTrue(mindustry.mod.ModFaultQuarantine.hasAnyQuarantined);

            wrapped.get("tick4");
            assertEquals(3, calls[0], "Quarantined hook must be skipped with zero re-execution");

            // 2. Retry un-quarantines and lets hook run again
            var recs = mindustry.mod.ModFaultQuarantine.getRecords();
            assertEquals(1, recs.size);
            assertTrue(mindustry.mod.ModFaultQuarantine.retry(recs.first().key));
            assertEquals(0, mindustry.mod.ModFaultQuarantine.quarantinedCount());
            assertFalse(mindustry.mod.ModFaultQuarantine.hasAnyQuarantined);

            // 3. Binary LinkageError quarantines immediately on strike 1
            int[] linkCalls = {0};
            arc.func.Cons<String> linkWrapped = mindustry.mod.ModFaultQuarantine.wrapEventListener(s -> {
                linkCalls[0]++;
                throw new NoSuchMethodError("old.mod.Api.missing()");
            }, "outdated-mod", "Trigger.draw");
            linkWrapped.get("f1");
            linkWrapped.get("f2");
            assertEquals(1, linkCalls[0], "LinkageError must quarantine immediately on strike 1");
            assertEquals(1, mindustry.mod.ModFaultQuarantine.quarantinedCount());

            // 4. Fatal OutOfMemoryError must NEVER be swallowed
            assertTrue(mindustry.mod.ModFaultQuarantine.isFatalJvmError(new OutOfMemoryError("oom")));
            assertFalse(mindustry.mod.ModFaultQuarantine.isFatalJvmError(new NullPointerException("npe")));
        }finally{
            mindustry.mod.ModFaultQuarantine.clearAll();
            mindustry.core.ForkQoL.modFaultQuarantine = prevEnabled;
        }
    }

    @Test
    public void drillBoostMultipliersMatchQuadraticVsLinearEngineMath(){
        var laser = (mindustry.world.blocks.production.Drill)mindustry.content.Blocks.laserDrill;
        assertEquals(laser.liquidBoostIntensity * laser.liquidBoostIntensity, laser.maxBoostMultiplier(), 0.001f,
            "Standard Drill booster must use squared liquidBoostIntensity matching DrillBuild steady-state math");

        var burst = (mindustry.world.blocks.production.BurstDrill)mindustry.content.Blocks.eruptionDrill;
        assertEquals(burst.liquidBoostIntensity, burst.maxBoostMultiplier(), 0.001f,
            "BurstDrill booster must use linear liquidBoostIntensity matching BurstDrillBuild math");

        var beam = (mindustry.world.blocks.production.BeamDrill)mindustry.content.Blocks.plasmaBore;
        assertEquals(beam.optionalBoostIntensity, beam.maxBoostMultiplier(), 0.001f,
            "BeamDrill booster must use linear optionalBoostIntensity");

        var crusher = (mindustry.world.blocks.production.WallCrafter)mindustry.content.Blocks.cliffCrusher;
        assertEquals(1f, crusher.maxBoostMultiplier(), 0.001f,
            "Unboostable WallCrafter (Cliff Crusher) must report 1.0x boost multiplier");
    }

    @Test
    public void unitOutlineShaderSourcesPassArcPreprocessorRules(){
        // Arc's Shader.preprocess() throws ArcRuntimeException if #ifdef GL_ES or #version appears in shader source
        try{
            var vertField = mindustry.graphics.OverlayRenderer.class.getDeclaredField("UNIT_OUTLINE_VERT");
            var fragField = mindustry.graphics.OverlayRenderer.class.getDeclaredField("UNIT_OUTLINE_FRAG");
            vertField.setAccessible(true);
            fragField.setAccessible(true);
            String vert = (String)vertField.get(null);
            String frag = (String)fragField.get(null);
            assertNotNull(vert);
            assertNotNull(frag);
            assertFalse(vert.contains("#ifdef GL_ES"), "Vertex shader must not contain #ifdef GL_ES");
            assertFalse(frag.contains("#ifdef GL_ES"), "Fragment shader must not contain #ifdef GL_ES");
            assertFalse(vert.contains("#version"), "Vertex shader must not contain #version");
            assertFalse(frag.contains("#version"), "Fragment shader must not contain #version");
            assertTrue(frag.contains("u_color") && frag.contains("u_rimPx") && frag.contains("u_glowPx"));
        }catch(Exception e){
            fail("Failed to inspect unit outline shader sources: " + e);
        }
    }

    @Test
    public void hardeningChecksBorderlessClampQuarantineRemoveAndChatScripts(){
        // 1. 1:1 DPI borderless +1px clamped by GPU (1920x1080 drawable vs 1920x1081 target) must NOT force 1081
        int[] clampedTarget = {0, 0, 1920, 1081};
        int[] syncedClamped = mindustry.core.ForkQoL.computeSyncedLogicalSize(1920, 1080, 1920, 1080, 1920, 1080, clampedTarget);
        assertNotNull(syncedClamped);
        assertEquals(1920, syncedClamped[0]);
        assertEquals(1080, syncedClamped[1], "Clamped 1080 drawable must stay 1080 to avoid infinite resize loop");

        // 2. QuarantinedEventCons supports Events.remove(originalListener) via QuarantineAwareSeq & equals()
        arc.func.Cons<String> original = s -> {};
        arc.func.Cons<String> wrapped = mindustry.mod.ModFaultQuarantine.wrapEventListener(original, "test-mod", "TestEvent");
        assertEquals(wrapped, original);
        arc.struct.Seq<arc.func.Cons<?>> rawSeq = new arc.struct.Seq<>();
        rawSeq.add(wrapped);
        var awareFieldSeq = new arc.struct.Seq<arc.func.Cons<?>>(rawSeq);
        assertTrue(awareFieldSeq.size == 1);
        try{
            Class<?> seqCls = Class.forName("mindustry.mod.ModFaultQuarantine$QuarantineAwareSeq");
            var ctor = seqCls.getDeclaredConstructor(arc.struct.Seq.class);
            ctor.setAccessible(true);
            @SuppressWarnings("unchecked")
            arc.struct.Seq<arc.func.Cons<?>> qSeq = (arc.struct.Seq<arc.func.Cons<?>>)ctor.newInstance(rawSeq);
            assertTrue(qSeq.remove(original), "Removing original delegate must remove its QuarantinedEventCons wrapper");
            assertEquals(0, qSeq.size);
        }catch(Exception e){
            fail("QuarantineAwareSeq removal test failed: " + e);
        }

        // 3. ChatTranslator: Ukrainian script detection, short non-English Latin, and custom MP server formats
        assertEquals("uk", mindustry.core.ChatTranslator.detectScriptLanguage("Привіт, потрібна допомога із залізом"));
        assertFalse(mindustry.core.ChatTranslator.looksLikeEnglish("hola amigo"), "Short non-English Latin must not be falsely skipped as English");
        var custom1 = mindustry.core.ChatTranslator.parseIncomingMessage("Alice » necesito silicio");
        assertTrue(custom1.isPlayerMessage);
        assertEquals("Alice", custom1.sender);
        assertEquals("necesito silicio", custom1.body);
        var custom2 = mindustry.core.ChatTranslator.parseIncomingMessage("[VIP] Bob: defend north");
        assertTrue(custom2.isPlayerMessage);
        assertEquals("[VIP] Bob", custom2.sender);
        assertEquals("defend north", custom2.body);
    }

    @Test
    public void drillPlacementSingleRowAndBoosterResourceColors(){
        // Single-row clean speed/boosted text tinted with the booster resource color
        var laser = (mindustry.world.blocks.production.Drill)mindustry.content.Blocks.laserDrill;
        assertEquals(mindustry.content.Liquids.water.color,
            mindustry.world.blocks.production.Drill.resolveBoosterColor(laser));
        String laserText = mindustry.world.blocks.production.Drill.formatDrillPlaceText(
            1.50f, laser.maxBoostMultiplier(), mindustry.world.blocks.production.Drill.resolveBoosterColor(laser));
        assertFalse(laserText.contains("\n"), "Placement text must be single-row");
        assertTrue(laserText.startsWith("1.50/[#"), "Boosted rate must be tinted by booster resource color: " + laserText);
        assertTrue(laserText.endsWith("[]"), "Color tag must close cleanly: " + laserText);

        var impact = (mindustry.world.blocks.production.BurstDrill)mindustry.content.Blocks.impactDrill;
        assertEquals(mindustry.content.Liquids.ozone.color,
            mindustry.world.blocks.production.Drill.resolveBoosterColor(impact));

        var plasma = (mindustry.world.blocks.production.BeamDrill)mindustry.content.Blocks.plasmaBore;
        assertEquals(mindustry.content.Liquids.hydrogen.color,
            mindustry.world.blocks.production.Drill.resolveBoosterColor(plasma));

        var largePlasma = (mindustry.world.blocks.production.BeamDrill)mindustry.content.Blocks.largePlasmaBore;
        assertEquals(mindustry.content.Liquids.nitrogen.color,
            mindustry.world.blocks.production.Drill.resolveBoosterColor(largePlasma));

        var largeCrusher = (mindustry.world.blocks.production.WallCrafter)mindustry.content.Blocks.largeCliffCrusher;
        assertEquals(mindustry.content.Items.graphite.color,
            mindustry.world.blocks.production.Drill.resolveBoosterColor(largeCrusher));

        // Unboostable drill shows only clean speed with no slash or extra text
        var crusher = (mindustry.world.blocks.production.WallCrafter)mindustry.content.Blocks.cliffCrusher;
        assertEquals("1.09", mindustry.world.blocks.production.Drill.formatDrillPlaceText(
            1.09f, crusher.maxBoostMultiplier(), mindustry.world.blocks.production.Drill.resolveBoosterColor(crusher)));

        // HSV minimum brightness floor lifts dark resources (e.g. Oil and Water) for dark-terrain legibility
        float[] hsv = new float[3];
        mindustry.world.blocks.production.Drill.brightenBoosterColor(mindustry.content.Liquids.oil.color, new arc.graphics.Color()).toHsv(hsv);
        assertTrue(hsv[2] >= 0.87f, "Dark booster color must meet HSV minimum brightness floor (got V=" + hsv[2] + ")");
        mindustry.world.blocks.production.Drill.brightenBoosterColor(mindustry.content.Liquids.water.color, new arc.graphics.Color()).toHsv(hsv);
        assertTrue(hsv[2] >= 0.95f, "Deep blue Water booster must be lifted for legibility (got V=" + hsv[2] + ")");
    }

    @Test
    public void playerStickerTracksPlayerAcrossRespawnAndUnitSwitch(){
        // Create an isolated world with two units and a connected player
        Vars.world.resize(16, 16);
        for(int x = 0; x < 16; x++){
            for(int y = 0; y < 16; y++){
                Vars.world.tiles.set(x, y, new mindustry.world.Tile(x, y, mindustry.content.Blocks.stone, mindustry.content.Blocks.air, mindustry.content.Blocks.air));
            }
        }
        boolean prevFog = Vars.state.rules.fog;
        int prevCap = Vars.state.rules.unitCap;
        boolean prevCapVar = Vars.state.rules.unitCapVariable;
        Vars.state.rules.fog = false;
        Vars.state.rules.unitCap = 20;
        Vars.state.rules.unitCapVariable = false;
        var p = mindustry.gen.Player.create();
        p.name = "[sky]Tester[]";
        p.team(Team.sharded);
        p.add();

        var local = mindustry.gen.Player.create();
        local.team(Team.sharded);
        var prevPlayer = Vars.player;
        Vars.player = local;

        var u1 = mindustry.content.UnitTypes.dagger.spawn(Team.sharded, 32f, 32f);
        p.unit(u1);

        var sp = new mindustry.ui.sidebar.StickersPanel(new mindustry.ui.sidebar.StickersPanel.Host(){
            @Override public void guardScrollFocus(arc.scene.ui.ScrollPane pane){}
            @Override public void scrollToBottom(arc.scene.ui.ScrollPane pane){}
            @Override public void scrollToBottomInstant(arc.scene.ui.ScrollPane pane){}
            @Override public boolean isStickersTabVisible(){ return true; }
            @Override public boolean isPointOverSidebar(float stageX, float stageY){ return false; }
            @Override public void openStickersTab(){}
        });

        try{
            sp.addTarget(u1, u1.id);
            assertEquals(1, sp.count());

            // Kill unit 1 (simulating player death before respawn) -> sticker freezes temporarily, NOT permanently lost
            p.clearUnit();
            u1.remove();
            var updateMethod = mindustry.ui.sidebar.StickersPanel.class.getDeclaredMethod("updateWatchlistState");
            updateMethod.setAccessible(true);
            updateMethod.invoke(sp);

            var wlField = mindustry.ui.sidebar.StickersPanel.class.getDeclaredField("watchlist");
            wlField.setAccessible(true);
            var wl = (arc.struct.Seq<?>)wlField.get(sp);
            Object entry = wl.first();
            var permLostF = entry.getClass().getDeclaredField("permanentlyLost");
            permLostF.setAccessible(true);
            var lostF = entry.getClass().getDeclaredField("lost");
            lostF.setAccessible(true);
            var targetF = entry.getClass().getDeclaredField("target");
            targetF.setAccessible(true);
            var unitIdF = entry.getClass().getDeclaredField("unitId");
            unitIdF.setAccessible(true);
            var nameF = entry.getClass().getDeclaredField("lastPlayerName");
            nameF.setAccessible(true);

            assertFalse(permLostF.getBoolean(entry), "Respawning player must NOT permanently kill the sticker");
            assertTrue(lostF.getBoolean(entry), "Sticker pauses temporarily while player has no live unit");
            assertTrue(((String)nameF.get(entry)).contains("Tester"), "Player name must be stored for viewport display");

            // Player respawns into a brand-new unit -> sticker seamlessly rebinds and resumes live!
            var u2 = mindustry.content.UnitTypes.nova.spawn(Team.sharded, 48f, 48f);
            p.unit(u2);
            updateMethod.invoke(sp);

            assertFalse(permLostF.getBoolean(entry));
            assertFalse(lostF.getBoolean(entry), "Sticker must resume live once player respawns (p.dead=" + p.dead()
                + ", p.added=" + p.isAdded() + ", p.unit=" + p.unit() + ", u2.added=" + u2.isAdded()
                + ", u2.dead=" + u2.dead + ", u2.health=" + u2.health + ", u2.valid=" + u2.isValid()
                + ", u2.team=" + u2.team + ", local.team=" + local.team() + ", fog=" + Vars.state.rules.fog
                + ", vis=" + mindustry.ui.fragments.PlacementFragment.isTargetVisibleToTeam(u2, u2.id, local.team(), mindustry.core.ForkQoL.enemyHoverInfo) + ")");
            assertSame(u2, targetF.get(entry), "Sticker must rebind to the player's new unit");
            assertEquals(u2.id, unitIdF.getInt(entry));

            // Trying to sticker the same player again must deduplicate instead of adding a 2nd card
            sp.addTarget(u2, u2.id);
            assertEquals(1, sp.count(), "Re-stickering same player after respawn must deduplicate");

            // Player disconnects -> now permanently lost
            p.remove();
            updateMethod.invoke(sp);
            assertTrue(permLostF.getBoolean(entry), "Disconnected player sticker becomes permanently lost");
            assertTrue(lostF.getBoolean(entry));
        }catch(Exception e){
            fail("Player-locked sticker test failed: " + e);
        }finally{
            u1.remove();
            if(p.unit() != null) p.unit().remove();
            p.remove();
            Vars.player = prevPlayer;
            Vars.state.rules.fog = prevFog;
            Vars.state.rules.unitCap = prevCap;
            Vars.state.rules.unitCapVariable = prevCapVar;
        }
    }

    @Test
    public void dragBridgeNearestConeAllowsDistanceDivergenceButRejectsWideAngle(){
        Vars.world.resize(20, 20);
        for(int x = 0; x < 20; x++){
            for(int y = 0; y < 20; y++){
                Vars.world.tiles.set(x, y, new mindustry.world.Tile(x, y, mindustry.content.Blocks.stone, mindustry.content.Blocks.air, mindustry.content.Blocks.air));
            }
        }
        Vars.world.tile(5, 5).setBlock(mindustry.content.Blocks.itemBridge, Team.sharded);
        Vars.world.tile(7, 5).setBlock(mindustry.content.Blocks.itemBridge, Team.sharded); // +2 East
        Vars.world.tile(9, 5).setBlock(mindustry.content.Blocks.itemBridge, Team.sharded); // +4 East
        Vars.world.tile(5, 7).setBlock(mindustry.content.Blocks.itemBridge, Team.sharded); // +2 North

        var origin = (mindustry.world.blocks.distribution.ItemBridge.ItemBridgeBuild)Vars.world.build(5, 5);
        var eastNear = Vars.world.build(7, 5);
        var eastFar = Vars.world.build(9, 5);
        var north = Vars.world.build(5, 7);

        // 1. Overshooting modestly past eastFar (~2.5 tiles past) along slight angle snaps to eastFar
        float farX = origin.x + 6.5f * Vars.tilesize;
        float farY = origin.y + 0.6f * Vars.tilesize;
        assertSame(eastFar, mindustry.ui.fragments.BlockConfigFragment.findBestBridgeDragTarget(origin, farX, farY, null));

        // 1b. Dragging way too far away (+15 tiles past) must NOT infinitely snap — returns null to cancel cleanly
        assertNull(mindustry.ui.fragments.BlockConfigFragment.findBestBridgeDragTarget(origin, origin.x + 19f * Vars.tilesize, origin.y, null));

        // 2. Dragging near eastNear (1.8 tiles East, slight angle) picks eastNear over eastFar
        float nearX = origin.x + 1.8f * Vars.tilesize;
        float nearY = origin.y + 0.15f * Vars.tilesize;
        assertSame(eastNear, mindustry.ui.fragments.BlockConfigFragment.findBestBridgeDragTarget(origin, nearX, nearY, null));

        // 3. Wide 45-degree diagonal drag between East and North (> 18 deg from both) returns null (never jumps sideways)
        float diagX = origin.x + 3f * Vars.tilesize;
        float diagY = origin.y + 3f * Vars.tilesize;
        assertNull(mindustry.ui.fragments.BlockConfigFragment.findBestBridgeDragTarget(origin, diagX, diagY, null));

        // 4. Direct hover always wins
        assertSame(north, mindustry.ui.fragments.BlockConfigFragment.findBestBridgeDragTarget(origin, north.x, north.y, north));

        // 5. Same bounded nearest-cone drag connect works on PowerNode, MassDriver, and LogicProcessor
        Vars.world.tile(12, 5).setBlock(mindustry.content.Blocks.powerNode, Team.sharded);
        Vars.world.tile(16, 5).setBlock(mindustry.content.Blocks.solarPanel, Team.sharded); // +4 East
        var node = Vars.world.build(12, 5);
        var panel = Vars.world.build(16, 5);
        assertSame(panel, mindustry.ui.fragments.BlockConfigFragment.findBestDragLinkTarget(
            node, node.x + 6.5f * Vars.tilesize, node.y + 0.4f * Vars.tilesize, null),
            "PowerNode drag should snap near target along tight angle cone");
        assertNull(mindustry.ui.fragments.BlockConfigFragment.findBestDragLinkTarget(
            node, node.x + 16f * Vars.tilesize, node.y, null),
            "PowerNode drag must not snap from far away");
        assertNull(mindustry.ui.fragments.BlockConfigFragment.findBestDragLinkTarget(
            node, node.x + 4f * Vars.tilesize, node.y + 4f * Vars.tilesize, null),
            "PowerNode drag must reject wide 45-degree angle divergence");

        Vars.world.tile(4, 14).setBlock(mindustry.content.Blocks.massDriver, Team.sharded);
        Vars.world.tile(14, 14).setBlock(mindustry.content.Blocks.massDriver, Team.sharded); // +10 East
        var drv1 = Vars.world.build(4, 14);
        var drv2 = Vars.world.build(14, 14);
        assertSame(drv2, mindustry.ui.fragments.BlockConfigFragment.findBestDragLinkTarget(
            drv1, drv1.x + 13.5f * Vars.tilesize, drv1.y + 1.0f * Vars.tilesize, null),
            "MassDriver drag should snap near target MassDriver within tight angle cone");
        assertNull(mindustry.ui.fragments.BlockConfigFragment.findBestDragLinkTarget(
            drv1, drv1.x + 26f * Vars.tilesize, drv1.y, null),
            "MassDriver drag must not snap from across the map");

        Vars.world.tile(2, 2).setBlock(mindustry.content.Blocks.microProcessor, Team.sharded);
        Vars.world.tile(2, 6).setBlock(mindustry.content.Blocks.duo, Team.sharded); // +4 North
        var proc = Vars.world.build(2, 2);
        var duo = Vars.world.build(2, 6);
        assertSame(duo, mindustry.ui.fragments.BlockConfigFragment.findBestDragLinkTarget(
            proc, proc.x + 0.3f * Vars.tilesize, proc.y + 6.5f * Vars.tilesize, null),
            "LogicProcessor drag should snap near valid building along tight angle cone");
    }

    @Test
    void testSidebarKeyboardShortcutBehavesLikeEnterChat(){
        mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        try{
            mindustry.ui.sidebar.SidebarTools.register(
                new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_CHAT).title("Chat").order(10));
            mindustry.ui.sidebar.SidebarTools.register(
                new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_ALERTS).title("Watcher").order(20));
            mindustry.ui.sidebar.SidebarTools.register(
                new mindustry.ui.sidebar.SidebarTool(mindustry.ui.sidebar.SidebarTools.ID_CONSOLE).title("Console").order(30));

            LeftSidebarFragment sidebar = new LeftSidebarFragment();
            assertFalse(sidebar.isExpanded());
            assertFalse(sidebar.isKeyboardSessionOpen());

            // 1. Triggering a sidebar slot from keyboard shortcut while collapsed opens in Enter-style keyboard session
            assertTrue(sidebar.triggerSidebarToolSlot(1));
            assertTrue(sidebar.isExpanded());
            assertTrue(sidebar.isKeyboardSessionOpen(), "Keyboard shortcut must enter Enter-style keyboard session");
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, sidebar.activeToolId());

            // 2. Switching to another slot via keyboard shortcut preserves the keyboard session (does not auto-collapse)
            assertTrue(sidebar.triggerSidebarToolSlot(0));
            assertTrue(sidebar.isExpanded());
            assertTrue(sidebar.isKeyboardSessionOpen(), "Switching slots via keyboard must preserve keyboard session");
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CHAT, sidebar.activeToolId());

            // 3. Pressing the same slot shortcut again collapses the keyboard-opened sidebar cleanly
            assertTrue(sidebar.triggerSidebarToolSlot(0));
            assertFalse(sidebar.isExpanded(), "Pressing active slot shortcut again should collapse keyboard-opened sidebar");
            assertFalse(sidebar.isKeyboardSessionOpen());

            // 4. Console shortcut (F8 / toggleConsoleInput) while collapsed also enters keyboard session
            sidebar.toggleConsoleInput();
            assertTrue(sidebar.isExpanded());
            assertTrue(sidebar.isKeyboardSessionOpen(), "Console shortcut while collapsed must enter Enter-style keyboard session");
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_CONSOLE, sidebar.activeToolId());

            // 5. Mouse-wheel stepping on the rail does not treat the session as keyboard-opened
            assertTrue(sidebar.stepSidebarToolSlot(-1));
            assertTrue(sidebar.isExpanded());
            assertFalse(sidebar.isKeyboardSessionOpen(), "Rail mouse wheel stepping should clear keyboard session");
            assertEquals(mindustry.ui.sidebar.SidebarTools.ID_ALERTS, sidebar.activeToolId());

            sidebar.collapseSidebar();
            assertFalse(sidebar.isExpanded());
        }finally{
            mindustry.ui.sidebar.SidebarTools.resetAllForTests();
        }
    }

    @Test
    void testDriverLinesToggleAndPerformancePresetTiers(){
        boolean prevDriverLines = ForkQoL.driverLines;
        boolean prevMulticore = mindustry.async.MultiCoreConfig.enabled;
        boolean prevInstancing = mindustry.async.MultiCoreConfig.gpuInstancing;
        int prevDedup = mindustry.async.MultiCoreConfig.effectDedupMode;
        boolean prevZoomLod = ForkQoL.zoomLod;
        int prevSimCap = ForkQoL.simTickCap;
        int prevLightRes = ForkQoL.lightResolution;
        int prevBloomRes = ForkQoL.bloomResolution;
        int prevMinimap = ForkQoL.minimapQuality;
        boolean prevBloom = Core.settings.getBool("bloom", true);
        boolean prevLight = Core.settings.getBool("drawlight", true);
        boolean prevWeather = Core.settings.getBool("showweather", true);
        boolean prevAnimWater = Core.settings.getBool("animatedwater", true);

        try{
            // 1. Always-on driver lines toggle syncs with Core.settings & hasAnyWorldOverlay()
            Core.settings.put("qol.driverlines", false);
            ForkQoL.syncFromSettings();
            assertFalse(ForkQoL.driverLines);
            Core.settings.put("qol.driverlines", true);
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.driverLines);
            assertTrue(ForkQoL.hasAnyWorldOverlay());

            // Verify MassDriverBuild.linkedBuilding() returns valid linked target and null when unlinked
            Vars.world.resize(20, 20);
            for(int x = 0; x < 20; x++){
                for(int y = 0; y < 20; y++){
                    Vars.world.tiles.set(x, y, new mindustry.world.Tile(x, y, mindustry.content.Blocks.stone, mindustry.content.Blocks.air, mindustry.content.Blocks.air));
                }
            }
            Vars.world.tile(4, 4).setBlock(mindustry.content.Blocks.massDriver, Team.sharded);
            Vars.world.tile(12, 4).setBlock(mindustry.content.Blocks.massDriver, Team.sharded);
            var d1 = (mindustry.world.blocks.distribution.MassDriver.MassDriverBuild)Vars.world.build(4, 4);
            var d2 = (mindustry.world.blocks.distribution.MassDriver.MassDriverBuild)Vars.world.build(12, 4);
            assertNull(d1.linkedBuilding());
            d1.link = d2.pos();
            assertSame(d2, d1.linkedBuilding());

            // 2. All 4 Performance Preset tiers apply cleanly and round-trip detectActivePerformancePreset()
            for(ForkQoL.PerformancePreset preset : ForkQoL.PerformancePreset.all){
                ForkQoL.applyPerformancePreset(preset);
                assertEquals(preset, ForkQoL.detectActivePerformancePreset(), "Preset must detect cleanly right after apply: " + preset);
                assertEquals(preset.lightResolution, ForkQoL.lightResolution);
                assertEquals(preset.bloomResolution, ForkQoL.bloomResolution);
                assertEquals(preset.effectDedupMode, mindustry.async.MultiCoreConfig.effectDedupMode);
                assertEquals(preset.effectiveSimTickCap(), ForkQoL.simTickCap);
                assertEquals(preset.minimapQuality, ForkQoL.minimapQuality);
                assertEquals(preset.bloom, Core.settings.getBool("bloom", true));
                assertEquals(preset.drawLight, Core.settings.getBool("drawlight", true));
                assertEquals(preset.showWeather, Core.settings.getBool("showweather", true));
                assertEquals(preset.animatedWater, Core.settings.getBool("animatedwater", true));
            }

            // 3. Ultra uses 60 TPS time-slicing and Quality restores Uncapped + full visuals
            ForkQoL.applyPerformancePreset(ForkQoL.PerformancePreset.ultra);
            assertEquals(SimTickPacer.MIN_CAP_TPS, ForkQoL.simTickCap);
            assertFalse(Core.settings.getBool("bloom", true));
            assertFalse(Core.settings.getBool("drawlight", true));

            ForkQoL.applyPerformancePreset(ForkQoL.PerformancePreset.quality);
            assertEquals(SimTickPacer.TPS_UNCAPPED, ForkQoL.simTickCap);
            assertTrue(Core.settings.getBool("bloom", true));
            assertTrue(Core.settings.getBool("drawlight", true));

            // 4. Modifying a single knob switches detection to Custom (null)
            ForkQoL.lightResolution = ForkQoL.LIGHT_RES_MEDIUM;
            Core.settings.put("qol.lightresolution", ForkQoL.LIGHT_RES_MEDIUM);
            assertNull(ForkQoL.detectActivePerformancePreset(), "Tweaking one knob must report Custom (null)");
        }finally{
            ForkQoL.driverLines = prevDriverLines;
            Core.settings.put("qol.driverlines", prevDriverLines);
            mindustry.async.MultiCoreConfig.enabled = prevMulticore;
            Core.settings.put("multicore", prevMulticore);
            mindustry.async.MultiCoreConfig.gpuInstancing = prevInstancing;
            Core.settings.put("gpuinstancing", prevInstancing);
            mindustry.async.MultiCoreConfig.setEffectDedupMode(prevDedup);
            Core.settings.put("effectdedupmode", prevDedup);
            ForkQoL.zoomLod = prevZoomLod;
            Core.settings.put("qol.zoomlod", prevZoomLod);
            ForkQoL.simTickCap = prevSimCap;
            Core.settings.put("qol.simtickcap", prevSimCap <= 0 ? SimTickPacer.SLIDER_UNCAPPED_VALUE : prevSimCap);
            ForkQoL.lightResolution = prevLightRes;
            Core.settings.put("qol.lightresolution", prevLightRes);
            ForkQoL.bloomResolution = prevBloomRes;
            Core.settings.put("qol.bloomresolution", prevBloomRes);
            ForkQoL.minimapQuality = prevMinimap;
            Core.settings.put("qol.minimapquality", prevMinimap);
            Core.settings.put("bloom", prevBloom);
            Core.settings.put("drawlight", prevLight);
            Core.settings.put("showweather", prevWeather);
            Core.settings.put("animatedwater", prevAnimWater);
        }
    }

    @Test
    void testConsolePanelIncrementalAppendIndices(){
        assertEquals(-1, mindustry.ui.sidebar.ConsolePanel.computeAppendStartIndex(0, 0, false));
        // Initial population: 3 messages -> append indices 2, 1, 0 (oldest to newest)
        assertEquals(2, mindustry.ui.sidebar.ConsolePanel.computeAppendStartIndex(3, 0, false));
        // No new messages -> -1 (skip work)
        assertEquals(-1, mindustry.ui.sidebar.ConsolePanel.computeAppendStartIndex(3, 3, false));
        // 2 new profiler messages inserted at front (total 5, rendered 3) -> append only indices 1, 0
        assertEquals(1, mindustry.ui.sidebar.ConsolePanel.computeAppendStartIndex(5, 3, false));
        // After clear & 1 new message (total 1 < rendered 5) -> full rebuild starting at 0
        assertEquals(0, mindustry.ui.sidebar.ConsolePanel.computeAppendStartIndex(1, 5, false));
        // Explicit full rebuild -> start from oldest (total - 1)
        assertEquals(4, mindustry.ui.sidebar.ConsolePanel.computeAppendStartIndex(5, 3, true));
    }

    private static class MockArcImeBase{
        String lastSetText;
        String realText;
        int cursor;
    }

    private static class MockArcImeSub extends MockArcImeBase{
        MockArcImeSub(String realText, int cursor, String lastSetText){
            this.realText = realText;
            this.cursor = cursor;
            this.lastSetText = lastSetText;
        }
    }

    @Test
    void testImeInputGuardUnlocksDeadTextAndStrandedFocus(){
        arc.scene.Scene prevScene = Core.scene;
        arc.graphics.GL20 prevGl = Core.gl;
        mindustry.ui.ImeInputGuard.resetForTests();
        try{
            Core.gl = (arc.graphics.GL20)java.lang.reflect.Proxy.newProxyInstance(
                arc.graphics.GL20.class.getClassLoader(),
                new Class<?>[]{arc.graphics.GL20.class},
                (p, m, a) -> {
                    Class<?> rt = m.getReturnType();
                    if(rt == boolean.class) return false;
                    if(rt == int.class) return 0;
                    if(rt == float.class) return 0f;
                    if(rt == String.class) return "";
                    return null;
                }
            );
            arc.scene.Scene testScene = new arc.scene.Scene();
            Core.scene = testScene;

            arc.scene.ui.TextField.TextFieldStyle style = new arc.scene.ui.TextField.TextFieldStyle();
            style.font = new arc.graphics.g2d.Font(new arc.graphics.g2d.Font.FontData(), new arc.graphics.g2d.TextureRegion(), true);
            style.fontColor = arc.graphics.Color.white;

            arc.scene.ui.TextField fieldA = new arc.scene.ui.TextField("", style);
            arc.scene.ui.TextField fieldB = new arc.scene.ui.TextField("", style);
            fieldA.setOnlyFontChars(false);
            fieldB.setOnlyFontChars(false);
            testScene.add(fieldA);
            testScene.add(fieldB);

            final int[] nativeResetCalls = {0};
            final boolean[] lastKeepActive = {false};
            mindustry.ui.ImeInputGuard.setNativeImeResetCallback(keep -> {
                nativeResetCalls[0]++;
                lastKeepActive[0] = keep;
            });

            // 1. Committed text without trailing SDL_TEXTEDITING("") leaves stale imeData -> must auto-clear
            testScene.setKeyboardFocus(fieldA);
            fieldA.setText("hello nihao");
            String preCommitRef = fieldA.getText();
            fieldA.imeData = new MockArcImeSub("hello ", 6, preCommitRef);
            assertTrue(mindustry.ui.ImeInputGuard.isActivelyComposing(fieldA));

            // Simulate IME commit replacing text without clearing imeData (exact Arc bug)
            fieldA.setText("hello \u4f60\u597d");
            assertNotNull(fieldA.imeData);
            mindustry.ui.ImeInputGuard.update(false);
            assertNull(fieldA.imeData, "Stale imeData after IME commit must be cleared immediately so Backspace/arrows/clicks work");
            assertEquals("hello \u4f60\u597d", fieldA.getText(), "Committed text must be preserved");

            // 2. Focus lost while actively composing -> restore uncommitted ghost text and clear imeData
            fieldA.setText("abc ");
            fieldA.setCursorPosition(4);
            fieldA.setText("abc pinyin");
            fieldA.setSelection(4, 10);
            fieldA.imeData = new MockArcImeSub("abc ", 4, fieldA.getText());
            mindustry.ui.ImeInputGuard.update(false); // registers fieldA as lastFocusedField with active composition
            assertNotNull(fieldA.imeData);

            // Blur fieldA (clicking outside / closing sidebar / dialog opening)
            testScene.setKeyboardFocus(null);
            mindustry.ui.ImeInputGuard.update(false);
            assertNull(fieldA.imeData, "Blur must clear imeData so fieldA can never be bricked on future clicks");
            assertEquals("abc ", fieldA.getText(), "Uncommitted pre-edit ghost text must be rolled back on blur");
            assertEquals(4, fieldA.getCursorPosition());
            assertTrue(nativeResetCalls[0] >= 1);
            assertFalse(lastKeepActive[0]);

            // 3. Mouse click on an unfocused TextField with stranded imeData -> capture listener unbricks it BEFORE touchDown
            fieldB.setText("stuck_ghost");
            fieldB.setSelection(0, 11);
            fieldB.imeData = new MockArcImeSub("", 0, fieldB.getText());
            assertNull(testScene.getKeyboardFocus());

            arc.scene.event.InputEvent clickEv = new arc.scene.event.InputEvent();
            clickEv.type = arc.scene.event.InputEvent.InputEventType.touchDown;
            clickEv.keyCode = arc.input.KeyCode.mouseLeft;
            clickEv.targetActor = fieldB;
            fieldB.fire(clickEv);
            assertNull(fieldB.imeData, "Clicking a field with stranded imeData must clear imeData before TextFieldClickListener blocks it");
            assertEquals("", fieldB.getText(), "Stranded uncommitted ghost text must be restored on click");

            // 4. Enter during active IME composition blocks premature Chat/Console submission on that frame
            testScene.setKeyboardFocus(fieldA);
            fieldA.setText("ni");
            fieldA.imeData = new MockArcImeSub("", 0, fieldA.getText());
            mindustry.ui.ImeInputGuard.update(false);

            arc.scene.event.InputEvent enterEv = new arc.scene.event.InputEvent();
            enterEv.type = arc.scene.event.InputEvent.InputEventType.keyDown;
            enterEv.keyCode = arc.input.KeyCode.enter;
            enterEv.targetActor = fieldA;
            fieldA.fire(enterEv);
            assertTrue(mindustry.ui.ImeInputGuard.isEnterBlockedByIme(fieldA), "Enter during active IME composition must not prematurely submit chat");

            // 5. Escape during active IME composition cancels only composition and restores pre-edit text
            fieldA.setText("keep nihao");
            fieldA.imeData = new MockArcImeSub("keep ", 5, fieldA.getText());
            arc.scene.event.InputEvent escEv = new arc.scene.event.InputEvent();
            escEv.type = arc.scene.event.InputEvent.InputEventType.keyDown;
            escEv.keyCode = arc.input.KeyCode.escape;
            escEv.targetActor = fieldA;
            fieldA.fire(escEv);
            assertNull(fieldA.imeData);
            assertEquals("keep ", fieldA.getText(), "Escape during active IME must restore pre-edit text");
            assertTrue(mindustry.ui.ImeInputGuard.wasEscapeConsumedByIme());

            // 6. Alt+Tab (windowInBackground=true) clears active IME composition and restores cleanly on focus return
            fieldA.setText("ok ghost");
            fieldA.imeData = new MockArcImeSub("ok ", 3, fieldA.getText());
            mindustry.ui.ImeInputGuard.update(true);
            assertNull(fieldA.imeData);
            assertEquals("ok ", fieldA.getText());
            int beforeReturn = nativeResetCalls[0];
            mindustry.ui.ImeInputGuard.update(false);
            assertTrue(nativeResetCalls[0] > beforeReturn && lastKeepActive[0], "Returning from Alt+Tab must re-enable native text input");
        }finally{
            mindustry.ui.ImeInputGuard.resetForTests();
            Core.scene = prevScene;
            Core.gl = prevGl;
        }
    }
}
