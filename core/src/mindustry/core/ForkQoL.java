package mindustry.core;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.content.*;
import mindustry.entities.bullet.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.*;
import mindustry.world.blocks.defense.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.blocks.units.*;
import mindustry.world.consumers.*;
import mindustry.world.meta.*;

/**
 * Central configuration and pure helpers for fork-integrated QoL features.
 * Static fields are synced once per frame in {@link Renderer#update()} so hooks
 * elsewhere can short-circuit on a plain boolean check with zero allocation.
 */
public final class ForkQoL{
    public static float minZoomMult = 1.0f;
    public static float maxZoomMult = 1.0f;

    public static boolean unitBars = true;
    public static boolean unitStatusTimers = true;
    public static boolean unitItemCounts = true;
    public static boolean turretRanges = false;
    public static boolean enemyTurretRanges = true;
    public static float rangeOpacity = 0.80f;
    public static boolean enemyHoverInfo = true;
    public static boolean buildProgress = true;
    public static boolean driverLines = false;
    public static boolean logicLinks = true;
    public static int logicVarMaxRows = 12;
    public static float logicVarFontScale = 1.0f;

    public static boolean damagePopup = true;
    public static float damagePopupMin = 10f;

    public static boolean coreItemRates = true;
    public static boolean coreItemShowZero = true;
    public static int coreItemCols = 4;
    public static boolean consumeItemBars = true;
    public static boolean liquidBarDetails = true;
    public static boolean compactPowerDisplay = true;
    public static boolean balancedAudio = true;
    public static boolean muteOnBackground = true;
    public static boolean flashTaskbarOnEnd = true;
    public static boolean buildingHealthBarNumbers = true;
    public static boolean unitItemBar = true;
    public static boolean hideDecorativeBlocks = false;
    public static boolean placeItemRanges = true;
    public static boolean multiWaveSkip = true;
    public static boolean pressReleaseConfig = true;
    public static boolean leftSidebar = true;
    public static boolean blockServerOverlays = false;
    public static final int POWER_ALERT_ALWAYS = 310;
    public static int powerAlertWarnSec = 60;
    public static final int ALERT_HISTORY_FOREVER = 31;
    public static int alertHistoryMin = 5;
    public static boolean autoSnapshots = true;
    public static int snapshotIntervalMin = 3;
    public static int snapshotMaxCount = 15;
    public static final int SNAPSHOT_RETENTION_NEVER = 31;
    public static int snapshotRetentionDays = 14;
    public static boolean gameOverForcedPause = true;
    public static final int MINIMAP_VANILLA = 0;
    public static final int MINIMAP_BLOCK_COLORS = 1;
    public static final int MINIMAP_DETAILED_SPRITES = 2;
    public static int minimapQuality = MINIMAP_DETAILED_SPRITES;
    public static boolean minimapShowUnits = true;
    public static int simTickCap = SimTickPacer.TPS_UNCAPPED;
    public static final int BLOOM_RES_FULL = 0;
    public static final int BLOOM_RES_HALF = 1;
    public static final int BLOOM_RES_QUARTER = 2;
    public static int bloomResolution = BLOOM_RES_FULL;
    public static final int LIGHT_RES_HIGH = 0;
    public static final int LIGHT_RES_MEDIUM = 1;
    public static final int LIGHT_RES_LOW = 2;
    public static int lightResolution = LIGHT_RES_HIGH;
    public static boolean zoomLod = true;
    public static boolean modFaultQuarantine = true;

    public static int bloomResolutionDivisor(){
        return bloomResolution == BLOOM_RES_QUARTER ? 4 : (bloomResolution == BLOOM_RES_HALF ? 2 : 1);
    }

    public static int lightResolutionDivisor(){
        return lightResolution == LIGHT_RES_LOW ? 8 : (lightResolution == LIGHT_RES_MEDIUM ? 6 : 4);
    }

    public enum PerformancePreset{
        quality(
            true, true, true,
            MultiCoreConfig.DEDUP_DYNAMIC,
            SimTickPacer.SLIDER_UNCAPPED_VALUE,
            LIGHT_RES_HIGH, BLOOM_RES_FULL,
            true, true, true, true,
            MINIMAP_DETAILED_SPRITES
        ),
        balanced(
            true, true, true,
            MultiCoreConfig.DEDUP_BALANCED,
            SimTickPacer.SLIDER_UNCAPPED_VALUE,
            LIGHT_RES_MEDIUM, BLOOM_RES_HALF,
            true, true, true, true,
            MINIMAP_DETAILED_SPRITES
        ),
        performance(
            true, true, true,
            MultiCoreConfig.DEDUP_AGGRESSIVE,
            SimTickPacer.SLIDER_UNCAPPED_VALUE,
            LIGHT_RES_LOW, BLOOM_RES_QUARTER,
            true, true, false, true,
            MINIMAP_BLOCK_COLORS
        ),
        ultra(
            true, true, true,
            MultiCoreConfig.DEDUP_AGGRESSIVE,
            SimTickPacer.MIN_CAP_TPS,
            LIGHT_RES_LOW, BLOOM_RES_QUARTER,
            false, false, false, false,
            MINIMAP_VANILLA
        );

        public static final PerformancePreset[] all = values();

        public final boolean multicore;
        public final boolean gpuInstancing;
        public final boolean zoomLod;
        public final int effectDedupMode;
        public final int simTickCapSlider;
        public final int lightResolution;
        public final int bloomResolution;
        public final boolean bloom;
        public final boolean drawLight;
        public final boolean showWeather;
        public final boolean animatedWater;
        public final int minimapQuality;

        PerformancePreset(
            boolean multicore,
            boolean gpuInstancing,
            boolean zoomLod,
            int effectDedupMode,
            int simTickCapSlider,
            int lightResolution,
            int bloomResolution,
            boolean bloom,
            boolean drawLight,
            boolean showWeather,
            boolean animatedWater,
            int minimapQuality
        ){
            this.multicore = multicore;
            this.gpuInstancing = gpuInstancing;
            this.zoomLod = zoomLod;
            this.effectDedupMode = effectDedupMode;
            this.simTickCapSlider = simTickCapSlider;
            this.lightResolution = lightResolution;
            this.bloomResolution = bloomResolution;
            this.bloom = bloom;
            this.drawLight = drawLight;
            this.showWeather = showWeather;
            this.animatedWater = animatedWater;
            this.minimapQuality = minimapQuality;
        }

        public int effectiveSimTickCap(){
            return simTickCapSlider > SimTickPacer.MAX_CAP_TPS ? SimTickPacer.TPS_UNCAPPED : simTickCapSlider;
        }

        public String labelKey(){
            return "@setting.qol.perfpreset." + name();
        }

        public String summaryKey(){
            return "setting.qol.perfpreset." + name() + ".summary";
        }
    }

    public static void applyPerformancePreset(PerformancePreset preset){
        if(preset == null) return;
        int prevMinimapQuality = minimapQuality;

        MultiCoreConfig.enabled = preset.multicore;
        MultiCoreConfig.gpuInstancing = preset.gpuInstancing;
        MultiCoreConfig.setEffectDedupMode(preset.effectDedupMode);
        zoomLod = preset.zoomLod;
        simTickCap = preset.effectiveSimTickCap();
        lightResolution = preset.lightResolution;
        bloomResolution = preset.bloomResolution;
        minimapQuality = preset.minimapQuality;

        if(Core.settings != null){
            Core.settings.put("multicore", preset.multicore);
            Core.settings.put("gpuinstancing", preset.gpuInstancing);
            Core.settings.put("qol.zoomlod", preset.zoomLod);
            Core.settings.put("effectdedupmode", preset.effectDedupMode);
            Core.settings.put("qol.simtickcap", preset.simTickCapSlider);
            Core.settings.put("qol.lightresolution", preset.lightResolution);
            Core.settings.put("qol.bloomresolution", preset.bloomResolution);
            Core.settings.put("bloom", preset.bloom);
            Core.settings.put("drawlight", preset.drawLight);
            Core.settings.put("showweather", preset.showWeather);
            Core.settings.put("animatedwater", preset.animatedWater);
            Core.settings.put("qol.minimapquality", preset.minimapQuality);
        }

        if(!Vars.headless && Vars.renderer != null){
            Vars.renderer.toggleBloom(preset.bloom);
            if(prevMinimapQuality != minimapQuality && Vars.renderer.minimap != null){
                Vars.renderer.minimap.rebuildForQualityChange();
            }
        }
    }

    public static @Nullable PerformancePreset detectActivePerformancePreset(){
        boolean bloomOn = Core.settings == null || Core.settings.getBool("bloom", true);
        boolean drawLightOn = Core.settings == null || Core.settings.getBool("drawlight", true);
        boolean weatherOn = Core.settings == null || Core.settings.getBool("showweather", true);
        boolean animWaterOn = Core.settings == null || Core.settings.getBool("animatedwater", true);

        for(PerformancePreset p : PerformancePreset.all){
            if(MultiCoreConfig.enabled == p.multicore
                && MultiCoreConfig.gpuInstancing == p.gpuInstancing
                && zoomLod == p.zoomLod
                && MultiCoreConfig.effectDedupMode == p.effectDedupMode
                && simTickCap == p.effectiveSimTickCap()
                && lightResolution == p.lightResolution
                && bloomResolution == p.bloomResolution
                && bloomOn == p.bloom
                && drawLightOn == p.drawLight
                && weatherOn == p.showWeather
                && animWaterOn == p.animatedWater
                && minimapQuality == p.minimapQuality){
                return p;
            }
        }
        return null;
    }
    public static boolean showHiddenContent = false;
    public static boolean chatAutoTranslate = false;
    public static String chatTranslateTarget = "auto";
    public static String chatSendTranslateLang = "";
    public static String chatTranslateEmail = "";
    public static boolean chatTranslateGlossary = true;
    public static final String CHAT_TRANSLATE_SKIP_LANGS_KEY = "qol.chattranslateskiplangs";
    private static final ObjectSet<String> chatTranslateSkipLangSet = new ObjectSet<>();
    public static final String SIDEBAR_SCHEMATIC_TAGS_KEY = "qol.sidebarschematictags";

    public static void setMinimapShowUnits(boolean show){
        minimapShowUnits = show;
        if(Core.settings != null){
            Core.settings.put("qol.minimapshowunits", show);
        }
    }

    public static void setShowHiddenContent(boolean show){
        boolean changed = showHiddenContent != show;
        showHiddenContent = show;
        if(Core.settings != null){
            Core.settings.put("qol.showhiddencontent", show);
        }
        if(changed && Vars.state != null && Vars.state.isGame()
            && Vars.ui != null && Vars.ui.hudfrag != null && Vars.ui.hudfrag.blockfrag != null){
            Vars.ui.hudfrag.blockfrag.refreshIfBuilt();
        }
    }

    public static boolean allowHiddenSandboxBlocks(){
        return showHiddenContent
            && Vars.state != null
            && Vars.state.isGame()
            && (Vars.state.rules.infiniteResources || Vars.state.rules.editor)
            && (Vars.net == null || !Vars.net.client());
    }

    public static boolean isEnvironmentBlock(@Nullable Block block){
        return block instanceof Floor
            || block instanceof Prop
            || block instanceof RemoveWall
            || block instanceof TallBlock
            || block instanceof TreeBlock
            || block instanceof Cliff;
    }

    public static boolean isSandboxPlaceableEnvironmentBlock(@Nullable Block block){
        return isEnvironmentBlock(block)
            && block.placeablePlayer
            && !(block instanceof AirBlock)
            && !(block instanceof SpawnBlock)
            && !(block instanceof Cliff);
    }

    public static int environmentSortOrder(Block block){
        if(block instanceof RemoveWall || block instanceof RemoveOre) return 0;
        if(block instanceof OverlayFloor) return 1;
        if(block instanceof Floor) return 2;
        if(block instanceof StaticWall || block instanceof Cliff) return 3;
        return 4;
    }

    public static boolean isHiddenSandboxBlock(@Nullable Block block){
        if(block == null || !allowHiddenSandboxBlocks() || !block.placeablePlayer || block instanceof ConstructBlock){
            return false;
        }
        if(isEnvironmentBlock(block)){
            return isSandboxPlaceableEnvironmentBlock(block);
        }
        return block.buildVisibility != BuildVisibility.hidden;
    }

    public static void setChatAutoTranslate(boolean enabled){
        chatAutoTranslate = enabled;
        if(Core.settings != null){
            Core.settings.put("qol.chatautotranslate", enabled);
        }
    }

    public static void setChatSendTranslateLang(@Nullable String langCode){
        String normalized = "";
        if(langCode != null && !langCode.trim().isEmpty()){
            String resolved = ChatTranslator.normalizeLangCode(langCode.trim());
            normalized = resolved != null ? resolved : "";
        }
        chatSendTranslateLang = normalized;
        if(Core.settings != null){
            Core.settings.put("qol.chatsendtranslatelang", normalized);
        }
    }

    @SuppressWarnings("unchecked")
    public static Seq<String> getChatTranslateSkipLangs(){
        Seq<String> out = new Seq<>();
        if(Core.settings == null){
            for(String s : chatTranslateSkipLangSet){
                out.add(s);
            }
            return out;
        }
        Seq<String> raw = Core.settings.getJson(CHAT_TRANSLATE_SKIP_LANGS_KEY, Seq.class, String.class, Seq::new);
        if(raw != null){
            ObjectSet<String> seen = new ObjectSet<>();
            for(int i = 0; i < raw.size; i++){
                String l = raw.get(i);
                if(l != null && !l.isEmpty() && seen.add(l)){
                    out.add(l);
                }
            }
        }
        return out;
    }

    public static void saveChatTranslateSkipLangs(Seq<String> langs){
        chatTranslateSkipLangSet.clear();
        Seq<String> clean = new Seq<>();
        if(langs != null){
            for(int i = 0; i < langs.size; i++){
                String l = langs.get(i);
                if(l != null && !l.isEmpty() && chatTranslateSkipLangSet.add(l)){
                    clean.add(l);
                }
            }
        }
        if(Core.settings != null){
            Core.settings.putJson(CHAT_TRANSLATE_SKIP_LANGS_KEY, String.class, clean);
        }
    }

    public static boolean isChatTranslateLangSkipped(@Nullable String langCode){
        if(langCode == null || langCode.isEmpty()) return false;
        return chatTranslateSkipLangSet.contains(langCode);
    }

    public static boolean toggleChatTranslateSkipLang(String langCode){
        if(langCode == null || langCode.isEmpty()) return false;
        Seq<String> langs = getChatTranslateSkipLangs();
        boolean skipped;
        if(langs.contains(langCode)){
            langs.remove(langCode);
            skipped = false;
        }else{
            langs.add(langCode);
            skipped = true;
        }
        saveChatTranslateSkipLangs(langs);
        return skipped;
    }

    private static void syncChatTranslateSkipLangCache(){
        chatTranslateSkipLangSet.clear();
        if(Core.settings == null) return;
        Seq<String> langs = getChatTranslateSkipLangs();
        for(int i = 0; i < langs.size; i++){
            chatTranslateSkipLangSet.add(langs.get(i));
        }
    }

    @SuppressWarnings("unchecked")
    public static Seq<String> getSidebarSchematicTags(){
        Seq<String> out = new Seq<>();
        if(Core.settings == null) return out;
        Seq<String> raw = Core.settings.getJson(SIDEBAR_SCHEMATIC_TAGS_KEY, Seq.class, String.class, Seq::new);
        if(raw != null){
            ObjectSet<String> seen = new ObjectSet<>();
            for(int i = 0; i < raw.size; i++){
                String t = raw.get(i);
                if(t != null && !t.isEmpty() && seen.add(t)){
                    out.add(t);
                }
            }
        }
        return out;
    }

    public static void saveSidebarSchematicTags(Seq<String> tags){
        if(Core.settings == null) return;
        Seq<String> clean = new Seq<>();
        if(tags != null){
            ObjectSet<String> seen = new ObjectSet<>();
            for(int i = 0; i < tags.size; i++){
                String t = tags.get(i);
                if(t != null && !t.isEmpty() && seen.add(t)){
                    clean.add(t);
                }
            }
        }
        Core.settings.putJson(SIDEBAR_SCHEMATIC_TAGS_KEY, String.class, clean);
    }

    public static boolean isSidebarSchematicTag(@Nullable String tag){
        if(tag == null || tag.isEmpty()) return false;
        return getSidebarSchematicTags().contains(tag);
    }

    public static boolean toggleSidebarSchematicTag(String tag){
        if(tag == null || tag.isEmpty()) return false;
        Seq<String> tags = getSidebarSchematicTags();
        boolean pinned;
        if(tags.contains(tag)){
            tags.remove(tag);
            pinned = false;
        }else{
            tags.add(tag);
            pinned = true;
        }
        saveSidebarSchematicTags(tags);
        return pinned;
    }

    public static void renameSidebarSchematicTag(String oldTag, String newTag){
        if(oldTag == null || newTag == null || oldTag.equals(newTag) || newTag.isEmpty()) return;
        Seq<String> tags = getSidebarSchematicTags();
        int idx = tags.indexOf(oldTag);
        if(idx >= 0){
            if(tags.contains(newTag)){
                tags.remove(idx);
            }else{
                tags.set(idx, newTag);
            }
            saveSidebarSchematicTags(tags);
        }
    }

    public static void removeSidebarSchematicTag(String tag){
        if(tag == null || tag.isEmpty()) return;
        Seq<String> tags = getSidebarSchematicTags();
        if(tags.remove(tag)){
            saveSidebarSchematicTags(tags);
        }
    }

    public static boolean moveSidebarSchematicTag(String tag, int delta){
        if(tag == null || delta == 0) return false;
        Seq<String> tags = getSidebarSchematicTags();
        int idx = tags.indexOf(tag);
        return idx >= 0 && reorderSidebarSchematicTag(tag, idx + delta);
    }

    /** Moves a pinned schematic tag directly to {@code targetIndex} (used by drag-to-reorder). */
    public static boolean reorderSidebarSchematicTag(String tag, int targetIndex){
        if(tag == null) return false;
        Seq<String> tags = getSidebarSchematicTags();
        int idx = tags.indexOf(tag);
        if(idx < 0) return false;
        int clamped = Mathf.clamp(targetIndex, 0, tags.size - 1);
        if(clamped == idx) return false;
        String moved = tags.remove(idx);
        tags.insert(clamped, moved);
        saveSidebarSchematicTags(tags);
        return true;
    }

    /** Returns a compact 1–2 code-point rail label that respects rendered glyph width across languages. */
    public static String formatRailTagText(@Nullable String rawTag, float maxWidthPx, Floatf<String> widthMeasurer){
        if(rawTag == null) return "?";
        String clean = Strings.stripColors(rawTag).replaceAll("\\[[#a-zA-Z0-9_-]*\\]", "").trim();
        if(clean.isEmpty()) return "?";

        int len = clean.length();
        int cp1 = clean.codePointAt(0);
        int c1Len = Character.charCount(cp1);
        String one = clean.substring(0, c1Len);
        if(c1Len >= len) return one;
        if(cp1 >= 0xE000 && cp1 <= 0xF8FF) return one;

        int cp2 = clean.codePointAt(c1Len);
        int c2Len = Character.charCount(cp2);
        String two = clean.substring(0, Math.min(len, c1Len + c2Len));
        if(widthMeasurer == null || widthMeasurer.get(two) <= maxWidthPx){
            return two;
        }
        return one;
    }

    private ForkQoL(){
    }

    public static boolean isDecorativeBlock(@Nullable Block block){
        return block instanceof Prop && !block.solid && block.alwaysReplace;
    }

    public static boolean shouldHideDecorativeBlock(@Nullable Block block){
        return hideDecorativeBlocks && (mindustry.Vars.state == null || !mindustry.Vars.state.isEditor()) && isDecorativeBlock(block);
    }

    public static boolean hasAnyWorldOverlay(){
        return unitBars || unitStatusTimers || turretRanges || enemyTurretRanges || buildProgress || driverLines || logicLinks || RangeViewerOverlay.isActive();
    }

    public static boolean isLeftSidebarActive(){
        return leftSidebar && !mindustry.Vars.mobile;
    }

    public static boolean isForcedPauseGameOver(){
        return mindustry.Vars.state != null && mindustry.Vars.state.afterGameOver
            && (mindustry.Vars.net == null || !mindustry.Vars.net.client())
            && (mindustry.Vars.state.isCampaign() || (gameOverForcedPause && !mindustry.Vars.state.won));
    }

    public static boolean shouldSuppressGameOverDialog(boolean isClient, boolean won, boolean isEditor){
        if(!gameOverForcedPause || isEditor) return false;
        return isClient || !won;
    }

    public static String formatProgressBarText(float fraction, float remainingSeconds){
        float pct = Mathf.clamp(fraction, 0f, 1f) * 100f;
        String pctStr = Strings.autoFixed(pct, 0) + "%";
        if(!Float.isFinite(remainingSeconds) || remainingSeconds <= 0f || pct >= 99.9f){
            return pctStr;
        }
        String timeStr = remainingSeconds < 10f
            ? Strings.autoFixed(remainingSeconds, 1) + "s"
            : Mathf.ceil(remainingSeconds) + "s";
        return pctStr + "  " + timeStr;
    }

    public static boolean canInspectBuilding(Building build, Team viewerTeam){
        return build != null && viewerTeam != null && (build.team == viewerTeam || (enemyHoverInfo && !build.inFogTo(viewerTeam)));
    }

    public static boolean canInspectUnit(Unit unit, Team viewerTeam){
        return unit != null && viewerTeam != null && (unit.team == viewerTeam || (enemyHoverInfo && !unit.inFogTo(viewerTeam)));
    }

    public static boolean shouldDrawEnemySelect(Building build, Team viewerTeam, boolean hoveringUnit){
        return build != null && viewerTeam != null && build.team != viewerTeam && !hoveringUnit && enemyHoverInfo && !build.inFogTo(viewerTeam);
    }

    public static boolean shouldDrawEnemyUnitRange(Unit unit, Team viewerTeam){
        return unit != null && viewerTeam != null && unit.team != viewerTeam && enemyHoverInfo && !unit.inFogTo(viewerTeam) && unit.range() > 0f;
    }

    public static boolean shouldDrawHoveredUnitRange(Unit unit, Team viewerTeam){
        return canInspectUnit(unit, viewerTeam) && unit.range() > 0f;
    }

    public static Color hoverNameColor(Team team){
        return (enemyHoverInfo && team != null) ? team.color : Color.white;
    }

    /**
     * Computes a DWM-composited borderless fullscreen rectangle {@code [x, y, w, h]} for {@code targetDisplay}.
     * Extends the window by 1 logical pixel past an unoccupied outer edge so Windows keeps the taskbar hidden
     * while preventing dGPU OpenGL drivers (NVIDIA/AMD) from hijacking the window into exclusive fullscreen flip
     * (preserving smooth Alt+Tab switching and visible Windows IME candidate popups without multi-monitor bleed).
     */
    public static int[] computeDwmBorderlessRect(int targetDisplay, int[][] allDisplayBounds){
        if(allDisplayBounds == null || allDisplayBounds.length == 0 || targetDisplay < 0 || targetDisplay >= allDisplayBounds.length){
            return null;
        }
        int[] target = allDisplayBounds[targetDisplay];
        if(target == null || target.length < 4 || target[2] <= 0 || target[3] <= 0){
            return null;
        }
        int x = target[0], y = target[1], w = target[2], h = target[3];
        boolean bottomBlocked = false, topBlocked = false, rightBlocked = false, leftBlocked = false;

        for(int i = 0; i < allDisplayBounds.length; i++){
            if(i == targetDisplay) continue;
            int[] o = allDisplayBounds[i];
            if(o == null || o.length < 4 || o[2] <= 0 || o[3] <= 0) continue;
            int ox = o[0], oy = o[1], ow = o[2], oh = o[3];

            boolean overlapX = ox < x + w && ox + ow > x;
            boolean overlapY = oy < y + h && oy + oh > y;

            if(overlapX){
                if(oy <= y + h && oy + oh > y + h) bottomBlocked = true;
                if(oy < y && oy + oh >= y) topBlocked = true;
            }
            if(overlapY){
                if(ox <= x + w && ox + ow > x + w) rightBlocked = true;
                if(ox < x && ox + ow >= x) leftBlocked = true;
            }
        }

        if(!bottomBlocked) return new int[]{x, y, w, h + 1};
        if(!topBlocked) return new int[]{x, y - 1, w, h + 1};
        if(!rightBlocked) return new int[]{x, y, w + 1, h};
        if(!leftBlocked) return new int[]{x - 1, y, w + 1, h};
        return new int[]{x, y, w, h + 1};
    }

    /**
     * Returns true when a Windows DWM borderless fullscreen window has not yet settled to its target
     * bounds (e.g. still maximized or undersized right after startup restore/borderless transitions).
     * Minimized windows are ignored so we never fight intentional minimization.
     */
    public static boolean needsBorderlessRectReapply(
        int drawableW,
        int drawableH,
        @Nullable int[] targetRect,
        boolean windowMaximized,
        boolean windowMinimized
    ){
        if(windowMinimized || targetRect == null || targetRect.length < 4 || targetRect[2] <= 0 || targetRect[3] <= 0){
            return false;
        }
        if(windowMaximized){
            return true;
        }
        return drawableW < targetRect[2] - 2 || drawableH < targetRect[3] - 2;
    }

    /**
     * Computes the logical window size {@code [w, h]} to sync {@code SdlGraphics} with the live GL drawable
     * size {@code (drawableW, drawableH)}. Preserves uniform HiDPI scaling when present, while rejecting
     * non-uniform startup/restore desyncs (such as Arc's initial 900x700 logical size against a maximized
     * backbuffer, which would otherwise shrink {@code HdpiUtils.glViewport} into the bottom-left corner).
     */
    public static @Nullable int[] computeSyncedLogicalSize(
        int drawableW,
        int drawableH,
        int curLogicalW,
        int curLogicalH,
        int curBackBufferW,
        int curBackBufferH,
        @Nullable int[] targetBorderlessRect
    ){
        if(drawableW <= 0 || drawableH <= 0){
            return null;
        }
        if(targetBorderlessRect != null && targetBorderlessRect.length >= 4
            && targetBorderlessRect[2] > 0 && targetBorderlessRect[3] > 0
            && drawableW >= targetBorderlessRect[2] - 2 && drawableH >= targetBorderlessRect[3] - 2){
            // At 1:1 DPI (drawable within 2px of target), always return the live GL drawable size so a GPU-clamped
            // +1px borderless height (e.g. 1080 vs 1081) never triggers a per-frame resize loop.
            if(Math.abs(drawableW - targetBorderlessRect[2]) <= 2 && Math.abs(drawableH - targetBorderlessRect[3]) <= 2){
                return new int[]{drawableW, drawableH};
            }
            return new int[]{targetBorderlessRect[2], targetBorderlessRect[3]};
        }
        if(curBackBufferW > 0 && curBackBufferH > 0 && curLogicalW > 0 && curLogicalH > 0
            && (curLogicalW != curBackBufferW || curLogicalH != curBackBufferH)){
            float scaleX = (float)curBackBufferW / (float)curLogicalW;
            float scaleY = (float)curBackBufferH / (float)curLogicalH;
            if(scaleX >= 1.15f && scaleX <= 4.0f && Math.abs(scaleX - scaleY) < 0.08f){
                int lw = Math.max(1, Math.round(drawableW / scaleX));
                int lh = Math.max(1, Math.round(drawableH / scaleY));
                return new int[]{lw, lh};
            }
        }
        return new int[]{drawableW, drawableH};
    }

    private static float settingsSyncTimer = 1f;

    public static void syncFromSettingsThrottled(float deltaSeconds){
        settingsSyncTimer += deltaSeconds;
        if(settingsSyncTimer >= 0.25f){
            syncFromSettings();
        }
    }

    public static void syncFromSettings(){
        settingsSyncTimer = 0f;
        if(Core.settings == null) return;
        int minPct = Mathf.clamp(Core.settings.getInt("qol.minzoompct", 100), 20, 200);
        int maxPct = Mathf.clamp(Core.settings.getInt("qol.maxzoompct", 100), 100, 300);
        minZoomMult = minPct / 100f;
        maxZoomMult = maxPct / 100f;

        unitBars = Core.settings.getBool("qol.unitbars", true);
        unitStatusTimers = Core.settings.getBool("qol.unitstatustimers", true);
        unitItemCounts = Core.settings.getBool("qol.unititemcounts", true);
        turretRanges = Core.settings.getBool("qol.turretranges", false);
        enemyTurretRanges = Core.settings.getBool("qol.enemyturretranges", true);
        rangeOpacity = Mathf.clamp(Core.settings.getInt("qol.rangeopacity", 80), 10, 100) / 100f;
        RangeViewerOverlay.syncFromSettings();
        enemyHoverInfo = Core.settings.getBool("qol.enemyhoverinfo", true);
        buildProgress = Core.settings.getBool("qol.buildprogress", true);
        driverLines = Core.settings.getBool("qol.driverlines", false);
        logicLinks = Core.settings.getBool("qol.logiclinks", true);
        logicVarMaxRows = Mathf.clamp(Core.settings.getInt("qol.logicvarmaxrows", 12), 0, 40);
        logicVarFontScale = Mathf.clamp(Core.settings.getInt("qol.logicvarfontpct", 100), 50, 150) / 100f;

        damagePopup = Core.settings.getBool("qol.damagepopup", true);
        damagePopupMin = Mathf.clamp(Core.settings.getInt("qol.damagepopupmin", 10), 1, 100);

        coreItemRates = Core.settings.getBool("qol.coreitemrates", true);
        coreItemShowZero = Core.settings.getBool("qol.coreitemshowzero", true);
        coreItemCols = Mathf.clamp(Core.settings.getInt("qol.coreitemcols", 4), 2, 10);
        consumeItemBars = Core.settings.getBool("qol.consumeitembars", true);
        liquidBarDetails = Core.settings.getBool("qol.liquidbardetails", true);
        compactPowerDisplay = Core.settings.getBool("qol.compactpowerdisplay", true);
        balancedAudio = Core.settings.getBool("qol.balancedaudio", true);
        muteOnBackground = Core.settings.getBool("qol.muteonbackground", true);
        flashTaskbarOnEnd = Core.settings.getBool("qol.flashtaskbaronend", true);
        buildingHealthBarNumbers = Core.settings.getBool("qol.buildinghealthbarnumbers", true);
        unitItemBar = Core.settings.getBool("qol.unititembar", true);
        hideDecorativeBlocks = Core.settings.getBool("hidedecorativeblocks", false);
        placeItemRanges = Core.settings.getBool("qol.placeitemranges", true);
        multiWaveSkip = Core.settings.getBool("qol.multiwaveskip", true);
        pressReleaseConfig = Core.settings.getBool("qol.pressreleaseconfig", true);
        leftSidebar = Core.settings.getBool("qol.leftsidebar", true);
        blockServerOverlays = Core.settings.getBool("qol.blockserveroverlays", false);
        powerAlertWarnSec = Mathf.clamp(Core.settings.getInt("qol.poweralertwarnsec", 60), 0, POWER_ALERT_ALWAYS);
        alertHistoryMin = Mathf.clamp(Core.settings.getInt("qol.alerthistorymin", 5), 1, ALERT_HISTORY_FOREVER);
        autoSnapshots = Core.settings.getBool("qol.autosnapshots", true);
        snapshotIntervalMin = Mathf.clamp(Core.settings.getInt("qol.snapshotintervalmin", 3), 1, 15);
        snapshotMaxCount = Mathf.clamp(Core.settings.getInt("qol.snapshotmaxcount", 15), 5, 30);
        snapshotRetentionDays = Mathf.clamp(Core.settings.getInt("qol.snapshotretentiondays", 14), 1, SNAPSHOT_RETENTION_NEVER);
        gameOverForcedPause = Core.settings.getBool("qol.gameoverforcedpause", true);
        minimapQuality = Mathf.clamp(Core.settings.getInt("qol.minimapquality", MINIMAP_DETAILED_SPRITES), MINIMAP_VANILLA, MINIMAP_DETAILED_SPRITES);
        minimapShowUnits = Core.settings.getBool("qol.minimapshowunits", true);
        // Migrate legacy v1 uncapped sentinel (135) to v2 uncapped sentinel (255) once so existing uncapped installs stay uncapped.
        if(!Core.settings.getBool("qol.simtickcap.v2", false)){
            if(Core.settings.has("qol.simtickcap") && Core.settings.getInt("qol.simtickcap", SimTickPacer.SLIDER_UNCAPPED_VALUE) == 135){
                Core.settings.put("qol.simtickcap", SimTickPacer.SLIDER_UNCAPPED_VALUE);
            }
            Core.settings.put("qol.simtickcap.v2", true);
        }
        int savedTickCap = Core.settings.getInt("qol.simtickcap", SimTickPacer.SLIDER_UNCAPPED_VALUE);
        simTickCap = (savedTickCap >= SimTickPacer.MIN_CAP_TPS && savedTickCap <= SimTickPacer.MAX_CAP_TPS) ? savedTickCap : SimTickPacer.TPS_UNCAPPED;
        bloomResolution = Mathf.clamp(Core.settings.getInt("qol.bloomresolution", BLOOM_RES_FULL), BLOOM_RES_FULL, BLOOM_RES_QUARTER);
        lightResolution = Mathf.clamp(Core.settings.getInt("qol.lightresolution", LIGHT_RES_HIGH), LIGHT_RES_HIGH, LIGHT_RES_LOW);
        zoomLod = Core.settings.getBool("qol.zoomlod", true);
        modFaultQuarantine = Core.settings.getBool("qol.modquarantine", true);
        showHiddenContent = Core.settings.getBool("qol.showhiddencontent", false);
        chatAutoTranslate = Core.settings.getBool("qol.chatautotranslate", false);
        chatTranslateTarget = Core.settings.getString("qol.chattranslatetarget", "auto");
        if(chatTranslateTarget == null || chatTranslateTarget.isEmpty()) chatTranslateTarget = "auto";
        String savedSendLang = Core.settings.getString("qol.chatsendtranslatelang", "");
        if(savedSendLang != null && !savedSendLang.isEmpty()){
            String resolved = ChatTranslator.normalizeLangCode(savedSendLang);
            chatSendTranslateLang = resolved != null ? resolved : "";
        }else{
            chatSendTranslateLang = "";
        }
        chatTranslateEmail = Core.settings.getString("qol.chattranslateemail", "");
        if(chatTranslateEmail == null) chatTranslateEmail = "";
        chatTranslateGlossary = Core.settings.getBool("qol.chattranslateglossary", true);
        syncChatTranslateSkipLangCache();
    }

    /**
     * Restores all fork QoL settings to vanilla Mindustry behavior (1.0x zoom, all extra overlays/HUD disabled).
     */
    public static void resetDefaults(){
        minZoomMult = 1.0f;
        maxZoomMult = 1.0f;

        unitBars = false;
        unitStatusTimers = false;
        unitItemCounts = false;
        turretRanges = false;
        enemyTurretRanges = false;
        rangeOpacity = 0.80f;
        enemyHoverInfo = false;
        buildProgress = false;
        logicLinks = false;
        logicVarMaxRows = 0;
        logicVarFontScale = 1.0f;

        damagePopup = false;
        damagePopupMin = 10f;

        coreItemRates = false;
        coreItemShowZero = false;
        coreItemCols = 4;
        consumeItemBars = false;
        liquidBarDetails = false;
        compactPowerDisplay = false;
        balancedAudio = false;
        muteOnBackground = false;
        flashTaskbarOnEnd = false;
        buildingHealthBarNumbers = false;
        unitItemBar = false;
        hideDecorativeBlocks = false;
        placeItemRanges = false;
        multiWaveSkip = false;
        pressReleaseConfig = false;
        leftSidebar = false;
        blockServerOverlays = false;
        powerAlertWarnSec = 60;
        alertHistoryMin = 5;
        autoSnapshots = false;
        snapshotIntervalMin = 3;
        snapshotMaxCount = 15;
        snapshotRetentionDays = 14;
        gameOverForcedPause = false;
        minimapQuality = MINIMAP_VANILLA;
        minimapShowUnits = true;
        bloomResolution = BLOOM_RES_FULL;
        lightResolution = LIGHT_RES_HIGH;
        modFaultQuarantine = false;
        showHiddenContent = false;
        chatAutoTranslate = false;
        chatTranslateTarget = "auto";
        chatSendTranslateLang = "";
        chatTranslateEmail = "";
        chatTranslateGlossary = true;
        chatTranslateSkipLangSet.clear();

        if(Core.settings != null){
            Core.settings.put("qol.minzoompct", 100);
            Core.settings.put("qol.maxzoompct", 100);
            Core.settings.put("qol.unitbars", false);
            Core.settings.put("qol.unitstatustimers", false);
            Core.settings.put("qol.unititemcounts", false);
            Core.settings.put("qol.turretranges", false);
            Core.settings.put("qol.enemyturretranges", false);
            Core.settings.put("qol.rangeopacity", 80);
            Core.settings.put("qol.enemyhoverinfo", false);
            Core.settings.put("qol.buildprogress", false);
            Core.settings.put("qol.logiclinks", false);
            Core.settings.put("qol.logicvarmaxrows", 0);
            Core.settings.put("qol.logicvarfontpct", 100);
            Core.settings.put("qol.damagepopup", false);
            Core.settings.put("qol.damagepopupmin", 10);
            Core.settings.put("qol.coreitemrates", false);
            Core.settings.put("qol.coreitemshowzero", false);
            Core.settings.put("qol.consumeitembars", false);
            Core.settings.put("qol.liquidbardetails", false);
            Core.settings.put("qol.compactpowerdisplay", false);
            Core.settings.put("qol.balancedaudio", false);
            Core.settings.put("qol.muteonbackground", false);
            Core.settings.put("qol.flashtaskbaronend", false);
            Core.settings.put("qol.buildinghealthbarnumbers", false);
            Core.settings.put("qol.unititembar", false);
            Core.settings.put("hidedecorativeblocks", false);
            Core.settings.put("qol.placeitemranges", false);
            Core.settings.put("qol.multiwaveskip", false);
            Core.settings.put("qol.pressreleaseconfig", false);
            Core.settings.put("qol.leftsidebar", false);
            Core.settings.put("qol.blockserveroverlays", false);
            Core.settings.put("qol.poweralertwarnsec", 60);
            Core.settings.put("qol.alerthistorymin", 5);
            Core.settings.put("qol.autosnapshots", false);
            Core.settings.put("qol.snapshotintervalmin", 3);
            Core.settings.put("qol.snapshotmaxcount", 15);
            Core.settings.put("qol.snapshotretentiondays", 14);
            Core.settings.put("qol.gameoverforcedpause", false);
            Core.settings.put("qol.minimapquality", MINIMAP_VANILLA);
            Core.settings.put("qol.minimapshowunits", true);
            Core.settings.put("qol.modquarantine", false);
            Core.settings.put("qol.showhiddencontent", false);
            Core.settings.put("qol.chatautotranslate", false);
            Core.settings.put("qol.chattranslatetarget", "auto");
            Core.settings.put("qol.chatsendtranslatelang", "");
            Core.settings.put("qol.chattranslateemail", "");
            Core.settings.put("qol.chattranslateglossary", true);
            Core.settings.putJson(CHAT_TRANSLATE_SKIP_LANGS_KEY, String.class, new Seq<>());
        }
    }

    public static final class PlacementRangeRing{
        public final float range;
        public final Color color;

        public PlacementRangeRing(float range, Color color){
            this.range = range;
            this.color = color;
        }
    }

    public static @Nullable Color projectorBoostColor(@Nullable Block block){
        if(block instanceof ForceProjector fp){
            if(fp.phaseRadiusBoost <= 0.01f) return null;
            if(fp.itemConsumer instanceof ConsumeItems ci && ci.items.length > 0 && ci.items[0] != null && ci.items[0].item != null){
                return ci.items[0].item.color;
            }
            if(fp.findConsumer(c -> c instanceof ConsumeItems ci && ci.booster) instanceof ConsumeItems ci && ci.items.length > 0 && ci.items[0] != null && ci.items[0].item != null){
                return ci.items[0].item.color;
            }
            return null;
        }
        if(block instanceof MendProjector mp){
            if(mp.phaseRangeBoost <= 0.01f) return null;
            Consume cons = mp.findConsumer(c -> c instanceof ConsumeItems ci && ci.booster);
            if(cons == null) cons = mp.findConsumer(c -> c instanceof ConsumeItems);
            if(cons instanceof ConsumeItems ci && ci.items.length > 0 && ci.items[0] != null && ci.items[0].item != null){
                return ci.items[0].item.color;
            }
            return null;
        }
        if(block instanceof OverdriveProjector op){
            if(!op.hasBoost || op.phaseRangeBoost <= 0.01f) return null;
            Consume cons = op.findConsumer(c -> c instanceof ConsumeItems ci && ci.booster);
            if(cons == null) cons = op.findConsumer(c -> c instanceof ConsumeItems);
            if(cons instanceof ConsumeItems ci && ci.items.length > 0 && ci.items[0] != null && ci.items[0].item != null){
                return ci.items[0].item.color;
            }
            return null;
        }
        return null;
    }

    public static void collectExtraPlacementRanges(@Nullable Block block, Seq<PlacementRangeRing> out){
        out.clear();
        if(block == null) return;
        if(block instanceof ItemTurret it){
            for(var entry : it.ammoTypes.entries()){
                Item item = entry.key;
                BulletType bullet = entry.value;
                if(item != null && bullet != null && Math.abs(bullet.rangeChange) > 0.01f){
                    float r = it.range + bullet.rangeChange;
                    if(r > 0.01f) out.add(new PlacementRangeRing(r, item.color));
                }
            }
        }else if(block instanceof LiquidTurret lt){
            for(var entry : lt.ammoTypes.entries()){
                Liquid liquid = entry.key;
                BulletType bullet = entry.value;
                if(liquid != null && bullet != null && Math.abs(bullet.rangeChange) > 0.01f){
                    float r = lt.range + bullet.rangeChange;
                    if(r > 0.01f) out.add(new PlacementRangeRing(r, liquid.color));
                }
            }
        }else if(block instanceof ContinuousLiquidTurret clt){
            for(var entry : clt.ammoTypes.entries()){
                Liquid liquid = entry.key;
                BulletType bullet = entry.value;
                if(liquid != null && bullet != null && Math.abs(bullet.rangeChange) > 0.01f){
                    float r = clt.range + bullet.rangeChange;
                    if(r > 0.01f) out.add(new PlacementRangeRing(r, liquid.color));
                }
            }
        }else if(block instanceof MendProjector mp){
            Color c = projectorBoostColor(mp);
            if(c != null) out.add(new PlacementRangeRing(mp.range + mp.phaseRangeBoost, c));
        }else if(block instanceof OverdriveProjector op){
            Color c = projectorBoostColor(op);
            if(c != null) out.add(new PlacementRangeRing(op.range + op.phaseRangeBoost, c));
        }else if(block instanceof ForceProjector fp){
            Color c = projectorBoostColor(fp);
            if(c != null) out.add(new PlacementRangeRing(fp.radius + fp.phaseRadiusBoost, c));
        }
        out.sort((a, b) -> Float.compare(a.range, b.range));
    }

    public static void drawExtraTurretPlacementRanges(@Nullable Turret turret, float wx, float wy){
        if(!placeItemRanges || turret == null) return;
        if(turret instanceof ItemTurret it){
            for(var entry : it.ammoTypes.entries()){
                Item item = entry.key;
                BulletType bullet = entry.value;
                if(item != null && bullet != null && Math.abs(bullet.rangeChange) > 0.01f){
                    float r = turret.range + bullet.rangeChange;
                    if(r > 0.01f) Drawf.dashCircle(wx, wy, r, item.color);
                }
            }
        }else if(turret instanceof LiquidTurret lt){
            for(var entry : lt.ammoTypes.entries()){
                Liquid liquid = entry.key;
                BulletType bullet = entry.value;
                if(liquid != null && bullet != null && Math.abs(bullet.rangeChange) > 0.01f){
                    float r = turret.range + bullet.rangeChange;
                    if(r > 0.01f) Drawf.dashCircle(wx, wy, r, liquid.color);
                }
            }
        }else if(turret instanceof ContinuousLiquidTurret clt){
            for(var entry : clt.ammoTypes.entries()){
                Liquid liquid = entry.key;
                BulletType bullet = entry.value;
                if(liquid != null && bullet != null && Math.abs(bullet.rangeChange) > 0.01f){
                    float r = turret.range + bullet.rangeChange;
                    if(r > 0.01f) Drawf.dashCircle(wx, wy, r, liquid.color);
                }
            }
        }
    }

    public static String formatCompactWaveTimer(float wavetimeTicks){
        int totalSeconds = Math.max(0, Mathf.floor(wavetimeTicks / 60f));
        int minutes = totalSeconds / 60;
        int seconds = totalSeconds % 60;
        return minutes + ":" + (seconds < 10 ? "0" : "") + seconds;
    }

    public static boolean canSkipWave(boolean waves, boolean waveSending, boolean hasPermission, int enemies, boolean spawning, int wave, int winWave, boolean allowMultiWaveSkip){
        if(!waves || !waveSending || !hasPermission) return false;
        if(winWave > 0 && wave >= winWave) return false;
        return allowMultiWaveSkip || (enemies == 0 && !spawning);
    }

    public static boolean isWaveInfoIgnoredUnit(@Nullable UnitType type){
        if(type == null) return true;
        if(type == UnitTypes.alpha || type == UnitTypes.beta || type == UnitTypes.gamma
            || type == UnitTypes.evoke || type == UnitTypes.incite || type == UnitTypes.emanate){
            return true;
        }
        // Dynamically detect modded core units from any registered CoreBlock
        if(Vars.content != null){
            var blocks = Vars.content.blocks();
            for(int i = 0; i < blocks.size; i++){
                if(blocks.get(i) instanceof mindustry.world.blocks.storage.CoreBlock cb && cb.unitType == type){
                    return true;
                }
            }
        }
        return false;
    }

    public static WaveSummary summarizeWave(Seq<SpawnGroup> spawns, int wave){
        return summarizeWave(spawns, wave, 1, 1, 1f);
    }

    public static WaveSummary summarizeWave(Seq<SpawnGroup> spawns, int wave, int groundSpawns, int flyerSpawns, float campaignSpawnMult){
        WaveSummary out = new WaveSummary();
        if(spawns == null || spawns.isEmpty()) return out;

        ObjectIntMap<UnitType> counts = new ObjectIntMap<>();
        ObjectFloatMap<UnitType> hpMap = new ObjectFloatMap<>();
        ObjectSet<UnitType> bossTypes = new ObjectSet<>();
        for(int i = 0; i < spawns.size; i++){
            SpawnGroup group = spawns.get(i);
            if(group == null || isWaveInfoIgnoredUnit(group.type)) continue;
            int perSite = group.getSpawned(wave);
            if(perSite <= 0) continue;

            if(campaignSpawnMult != 1f){
                perSite = Math.max(1, group.effect == StatusEffects.boss ?
                    (int)(perSite * campaignSpawnMult) :
                    Mathf.round(perSite * campaignSpawnMult));
            }
            int sites = group.spawn != -1 ? 1 : (group.type.flying ? Math.max(1, flyerSpawns) : Math.max(1, groundSpawns));
            int spawned = perSite * sites;

            counts.increment(group.type, 0, spawned);
            out.totalUnits += spawned;

            float shield = group.getShield(wave);
            float hpMult = group.effect != null ? group.effect.healthMultiplier : 1f;
            float groupHp = spawned * group.type.health * hpMult;
            float groupShield = spawned * shield;
            hpMap.increment(group.type, 0f, groupHp + groupShield);
            if(group.effect == StatusEffects.boss){
                out.hasBoss = true;
                bossTypes.add(group.type);
            }
            out.totalHp += groupHp;
            out.totalShield += groupShield;
        }

        for(ObjectIntMap.Entry<UnitType> entry : counts.entries()){
            out.groups.add(new UnitCount(entry.key, entry.value, hpMap.get(entry.key, 0f), bossTypes.contains(entry.key)));
        }
        out.groups.sort((a, b) -> {
            int bossCmp = Boolean.compare(b.hasBoss, a.hasBoss);
            if(bossCmp != 0) return bossCmp;
            int hpCmp = Float.compare(b.totalHp > 0f ? b.totalHp : b.type.health * b.count, a.totalHp > 0f ? a.totalHp : a.type.health * a.count);
            if(hpCmp != 0) return hpCmp;
            return Integer.compare(a.type.id, b.type.id);
        });
        return out;
    }

    public static WaveBoardSummary buildWaveBoard(@Nullable Seq<Unit> activeUnits, @Nullable WaveSummary nextWave){
        WaveBoardSummary out = new WaveBoardSummary();
        ObjectMap<UnitType, WaveUnitEntry> byType = new ObjectMap<>();

        if(activeUnits != null){
            for(int i = 0; i < activeUnits.size; i++){
                Unit u = activeUnits.get(i);
                if(u == null || u.dead() || !u.isValid() || isWaveInfoIgnoredUnit(u.type)) continue;
                WaveUnitEntry entry = byType.get(u.type);
                if(entry == null){
                    entry = new WaveUnitEntry(u.type);
                    byType.put(u.type, entry);
                    out.entries.add(entry);
                }
                float hp = Math.max(0f, u.health) + Math.max(0f, u.shield);
                entry.activeCount++;
                entry.activeHp += hp;
                out.activeHp += hp;
                if(u.isBoss()){
                    entry.activeBoss = true;
                }
            }
        }

        if(nextWave != null && nextWave.groups != null){
            for(int i = 0; i < nextWave.groups.size; i++){
                UnitCount uc = nextWave.groups.get(i);
                if(uc == null || uc.count <= 0 || isWaveInfoIgnoredUnit(uc.type)) continue;
                WaveUnitEntry entry = byType.get(uc.type);
                if(entry == null){
                    entry = new WaveUnitEntry(uc.type);
                    byType.put(uc.type, entry);
                    out.entries.add(entry);
                }
                float hp = uc.totalHp > 0f ? uc.totalHp : uc.type.health * uc.count;
                entry.nextCount += uc.count;
                entry.nextHp += hp;
                out.nextHp += hp;
                if(uc.hasBoss){
                    entry.nextBoss = true;
                }
            }
        }

        for(int i = 0; i < out.entries.size; i++){
            if(out.entries.get(i).isBoss()){
                out.hasBoss = true;
                break;
            }
        }

        out.entries.sort((a, b) -> {
            int bossCmp = Boolean.compare(b.isBoss(), a.isBoss());
            if(bossCmp != 0) return bossCmp;
            int hpCmp = Float.compare(b.activeHp + b.nextHp, a.activeHp + a.nextHp);
            if(hpCmp != 0) return hpCmp;
            return Integer.compare(a.type.id, b.type.id);
        });
        return out;
    }

    public static String formatCompactHp(float hp){
        if(Float.isNaN(hp) || hp <= 0f) return "0";
        if(hp >= 1_000_000f){
            return Strings.autoFixed(hp / 1_000_000f, 1) + "m";
        }
        if(hp >= 1000f){
            return Strings.autoFixed(hp / 1000f, 1) + "k";
        }
        return Long.toString(Math.round(hp));
    }

    public static String formatWaveHpSummary(float activeHp, float nextHp){
        if(activeHp > 0.5f && nextHp > 0.5f){
            return "[scarlet]HP[] [white]" + formatCompactHp(activeHp) + "[]\n[lightgray]+" + formatCompactHp(nextHp) + "[]";
        }
        if(activeHp > 0.5f){
            return "[scarlet]HP[] [white]" + formatCompactHp(activeHp) + "[]";
        }
        if(nextHp > 0.5f){
            return "[scarlet]HP[] [white]0[]\n[lightgray]+" + formatCompactHp(nextHp) + "[]";
        }
        return "";
    }

    public static String formatWaveUnitCounts(int activeCount, int nextCount){
        if(activeCount > 0 && nextCount > 0){
            return "[white]" + activeCount + "[][lightgray]+" + nextCount + "[]";
        }
        if(activeCount > 0){
            return "[white]" + activeCount + "[]";
        }
        if(nextCount > 0){
            return "[white]0[][lightgray]+" + nextCount + "[]";
        }
        return "";
    }

    private static @Nullable int[] cachedUnitTiers;
    private static int cachedTierUnitCount = -1, cachedTierBlockCount = -1;

    public static int unitTier(@Nullable UnitType type){
        if(type == null) return 1;
        if(mindustry.Vars.content != null){
            int uSize = mindustry.Vars.content.units().size;
            int bSize = mindustry.Vars.content.blocks().size;
            if(cachedUnitTiers == null || uSize != cachedTierUnitCount || bSize != cachedTierBlockCount || type.id >= cachedUnitTiers.length){
                int[] tiers = new int[uSize];
                Seq<Block> blocks = mindustry.Vars.content.blocks();
                for(int i = 0; i < blocks.size; i++){
                    Block b = blocks.get(i);
                    if(b instanceof UnitFactory uf){
                        for(int p = 0; p < uf.plans.size; p++){
                            UnitType u = uf.plans.get(p).unit;
                            if(u != null && u.id >= 0 && u.id < tiers.length){
                                tiers[u.id] = Math.max(tiers[u.id], 1);
                            }
                        }
                    }else if(b instanceof UnitAssembler ua){
                        for(int p = 0; p < ua.plans.size; p++){
                            UnitType u = ua.plans.get(p).unit;
                            if(u != null && u.id >= 0 && u.id < tiers.length){
                                tiers[u.id] = Math.max(tiers[u.id], 4 + p);
                            }
                        }
                    }
                }
                for(int pass = 0; pass < 6; pass++){
                    boolean changed = false;
                    for(int i = 0; i < blocks.size; i++){
                        if(blocks.get(i) instanceof Reconstructor rec){
                            for(int u = 0; u < rec.upgrades.size; u++){
                                UnitType[] pair = rec.upgrades.get(u);
                                if(pair == null || pair.length < 2 || pair[0] == null || pair[1] == null) continue;
                                int fromId = pair[0].id, toId = pair[1].id;
                                if(fromId < 0 || fromId >= tiers.length || toId < 0 || toId >= tiers.length) continue;
                                int fromTier = Math.max(1, tiers[fromId]);
                                if(tiers[fromId] != fromTier){
                                    tiers[fromId] = fromTier;
                                    changed = true;
                                }
                                if(tiers[toId] < fromTier + 1){
                                    tiers[toId] = fromTier + 1;
                                    changed = true;
                                }
                            }
                        }
                    }
                    if(!changed) break;
                }
                cachedUnitTiers = tiers;
                cachedTierUnitCount = uSize;
                cachedTierBlockCount = bSize;
            }
            if(type.id >= 0 && type.id < cachedUnitTiers.length && cachedUnitTiers[type.id] > 0){
                return cachedUnitTiers[type.id];
            }
        }
        return type.health < 350f ? 1 : type.health < 800f ? 2 : type.health < 4000f ? 3 : type.health < 12000f ? 4 : 5;
    }

    public static WaveDomainRows groupWaveBoardByDomain(@Nullable WaveBoardSummary board){
        WaveDomainRows out = new WaveDomainRows();
        if(board == null || board.entries.isEmpty()) return out;

        int maxTier = 0;
        for(int i = 0; i < board.entries.size; i++){
            WaveUnitEntry entry = board.entries.get(i);
            if(entry == null || entry.type == null) continue;
            maxTier = Math.max(maxTier, unitTier(entry.type));
        }
        if(maxTier <= 0) return out;
        out.maxTier = maxTier;

        WaveDomainRow airRow = new WaveDomainRow("Air");
        WaveDomainRow navalRow = new WaveDomainRow("Naval");
        WaveDomainRow groundRow = new WaveDomainRow("Ground");

        for(int i = 0; i < board.entries.size; i++){
            WaveUnitEntry entry = board.entries.get(i);
            if(entry == null || entry.type == null) continue;
            int tier = unitTier(entry.type);
            WaveDomainRow targetRow = entry.type.flying ? airRow : entry.type.naval ? navalRow : groundRow;

            if(tier == maxTier){
                if(targetRow.col1 == null) targetRow.col1 = new WaveTierGroup(maxTier);
                targetRow.col1.add(entry);
            }else if(maxTier >= 2 && tier == maxTier - 1){
                if(targetRow.col2 == null) targetRow.col2 = new WaveTierGroup(maxTier - 1);
                targetRow.col2.add(entry);
            }else{
                out.lowTiers.add(tier, entry);
            }
        }

        java.util.Comparator<WaveUnitEntry> unitSort = (a, b) -> {
            int bossCmp = Boolean.compare(b.isBoss(), a.isBoss());
            if(bossCmp != 0) return bossCmp;
            int hpCmp = Float.compare(b.activeHp + b.nextHp, a.activeHp + a.nextHp);
            if(hpCmp != 0) return hpCmp;
            int healthCmp = Float.compare(b.type.health, a.type.health);
            if(healthCmp != 0) return healthCmp;
            return Integer.compare(a.type.id, b.type.id);
        };

        WaveDomainRow[] allRows = {airRow, navalRow, groundRow};
        for(int i = 0; i < allRows.length; i++){
            WaveDomainRow r = allRows[i];
            if(r.isEmpty()) continue;
            if(r.col1 != null) r.col1.units.sort(unitSort);
            if(r.col2 != null) r.col2.units.sort(unitSort);
            out.topRows.add(r);
        }

        out.lowTiers.units.sort((a, b) -> {
            int tierCmp = Integer.compare(unitTier(b.type), unitTier(a.type));
            if(tierCmp != 0) return tierCmp;
            return unitSort.compare(a, b);
        });
        return out;
    }

    public static String formatLowTierRow(@Nullable WaveLowTierSummary low){
        if(low == null || low.isEmpty()) return "";
        String counts = formatWaveUnitCounts(low.activeCount, low.nextCount);
        String bossLabel = Core.bundle != null ? Core.bundle.get("hud.wave.boss", "BOSS") : "BOSS";
        return "[accent]" + low.tierRangeLabel() + "[] " + counts + (low.hasBoss ? " [scarlet]" + bossLabel + "[]" : "");
    }

    public static final class WaveTierGroup{
        public final int tier;
        public final Seq<WaveUnitEntry> units = new Seq<>();
        public int activeCount;
        public int nextCount;
        public float activeHp;
        public float nextHp;
        public boolean hasBoss;

        public WaveTierGroup(int tier){
            this.tier = tier;
        }

        public void add(WaveUnitEntry e){
            units.add(e);
            activeCount += e.activeCount;
            nextCount += e.nextCount;
            activeHp += e.activeHp;
            nextHp += e.nextHp;
            if(e.isBoss()) hasBoss = true;
        }
    }

    public static final class WaveDomainRow{
        public final String name;
        public @Nullable WaveTierGroup col1;
        public @Nullable WaveTierGroup col2;

        public WaveDomainRow(String name){
            this.name = name;
        }

        public String localizedName(){
            return Core.bundle != null ? Core.bundle.get("hud.wave.domain." + name.toLowerCase(java.util.Locale.ROOT), name) : name;
        }

        public boolean isEmpty(){
            return col1 == null && col2 == null;
        }
    }

    public static final class WaveLowTierSummary{
        public int minTier = Integer.MAX_VALUE;
        public int maxTier = 0;
        public final Seq<WaveUnitEntry> units = new Seq<>();
        public int activeCount;
        public int nextCount;
        public float activeHp;
        public float nextHp;
        public boolean hasBoss;

        public boolean isEmpty(){
            return units.isEmpty();
        }

        public void add(int tier, WaveUnitEntry e){
            if(tier < minTier) minTier = tier;
            if(tier > maxTier) maxTier = tier;
            units.add(e);
            activeCount += e.activeCount;
            nextCount += e.nextCount;
            activeHp += e.activeHp;
            nextHp += e.nextHp;
            if(e.isBoss()) hasBoss = true;
        }

        public String tierRangeLabel(){
            if(units.isEmpty()) return "";
            return minTier == maxTier ? "T" + minTier : "T" + minTier + "-" + maxTier;
        }
    }

    public static final class WaveDomainRows{
        public int maxTier;
        public final Seq<WaveDomainRow> topRows = new Seq<>(3);
        public final WaveLowTierSummary lowTiers = new WaveLowTierSummary();
    }

    public static final class WaveSummary{
        public final Seq<UnitCount> groups = new Seq<>();
        public int totalUnits;
        public float totalHp;
        public float totalShield;
        public boolean hasBoss;
    }

    public static final class UnitCount{
        public final UnitType type;
        public final int count;
        public final float totalHp;
        public final boolean hasBoss;

        public UnitCount(UnitType type, int count){
            this(type, count, 0f, false);
        }

        public UnitCount(UnitType type, int count, float totalHp, boolean hasBoss){
            this.type = type;
            this.count = count;
            this.totalHp = totalHp;
            this.hasBoss = hasBoss;
        }
    }

    public static final class WaveUnitEntry{
        public final UnitType type;
        public int activeCount;
        public int nextCount;
        public float activeHp;
        public float nextHp;
        public boolean activeBoss;
        public boolean nextBoss;

        public WaveUnitEntry(UnitType type){
            this.type = type;
        }

        public boolean isBoss(){
            return activeBoss || nextBoss;
        }
    }

    public static final class WaveBoardSummary{
        public final Seq<WaveUnitEntry> entries = new Seq<>();
        public float activeHp;
        public float nextHp;
        public boolean hasBoss;
    }
}
