package mindustry.core;

import arc.*;
import arc.graphics.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.content.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.environment.*;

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
    public static boolean enemyHoverInfo = true;
    public static boolean buildProgress = true;
    public static boolean logicLinks = true;
    public static int logicVarMaxRows = 12;
    public static float logicVarFontScale = 1.0f;

    public static boolean damagePopup = true;
    public static float damagePopupMin = 10f;

    public static boolean coreItemRates = true;
    public static boolean wavePreview = true;
    public static boolean consumeItemBars = true;
    public static boolean liquidBarDetails = true;
    public static boolean compactPowerDisplay = true;
    public static boolean balancedAudio = true;
    public static boolean muteOnBackground = true;
    public static boolean flashTaskbarOnEnd = true;
    public static boolean buildingHealthBarNumbers = true;
    public static boolean unitItemBar = true;
    public static boolean hideDecorativeBlocks = false;

    private ForkQoL(){
    }

    public static boolean isDecorativeBlock(@Nullable Block block){
        return block instanceof Prop && !block.solid && block.alwaysReplace;
    }

    public static boolean shouldHideDecorativeBlock(@Nullable Block block){
        return hideDecorativeBlocks && (mindustry.Vars.state == null || !mindustry.Vars.state.isEditor()) && isDecorativeBlock(block);
    }

    public static boolean hasAnyWorldOverlay(){
        return unitBars || unitStatusTimers || turretRanges || enemyTurretRanges || buildProgress || logicLinks;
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

    public static Color hoverNameColor(Team team){
        return (enemyHoverInfo && team != null) ? team.color : Color.white;
    }

    public static void syncFromSettings(){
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
        enemyHoverInfo = Core.settings.getBool("qol.enemyhoverinfo", true);
        buildProgress = Core.settings.getBool("qol.buildprogress", true);
        logicLinks = Core.settings.getBool("qol.logiclinks", true);
        logicVarMaxRows = Mathf.clamp(Core.settings.getInt("qol.logicvarmaxrows", 12), 0, 40);
        logicVarFontScale = Mathf.clamp(Core.settings.getInt("qol.logicvarfontpct", 100), 50, 150) / 100f;

        damagePopup = Core.settings.getBool("qol.damagepopup", true);
        damagePopupMin = Mathf.clamp(Core.settings.getInt("qol.damagepopupmin", 10), 1, 100);

        coreItemRates = Core.settings.getBool("qol.coreitemrates", true);
        wavePreview = Core.settings.getBool("qol.wavepreview", true);
        consumeItemBars = Core.settings.getBool("qol.consumeitembars", true);
        liquidBarDetails = Core.settings.getBool("qol.liquidbardetails", true);
        compactPowerDisplay = Core.settings.getBool("qol.compactpowerdisplay", true);
        balancedAudio = Core.settings.getBool("qol.balancedaudio", true);
        muteOnBackground = Core.settings.getBool("qol.muteonbackground", true);
        flashTaskbarOnEnd = Core.settings.getBool("qol.flashtaskbaronend", true);
        buildingHealthBarNumbers = Core.settings.getBool("qol.buildinghealthbarnumbers", true);
        unitItemBar = Core.settings.getBool("qol.unititembar", true);
        hideDecorativeBlocks = Core.settings.getBool("hidedecorativeblocks", false);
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
        enemyHoverInfo = false;
        buildProgress = false;
        logicLinks = false;
        logicVarMaxRows = 0;
        logicVarFontScale = 1.0f;

        damagePopup = false;
        damagePopupMin = 10f;

        coreItemRates = false;
        wavePreview = false;
        consumeItemBars = false;
        liquidBarDetails = false;
        compactPowerDisplay = false;
        balancedAudio = false;
        muteOnBackground = false;
        flashTaskbarOnEnd = false;
        buildingHealthBarNumbers = false;
        unitItemBar = false;
        hideDecorativeBlocks = false;

        if(Core.settings != null){
            Core.settings.put("qol.minzoompct", 100);
            Core.settings.put("qol.maxzoompct", 100);
            Core.settings.put("qol.unitbars", false);
            Core.settings.put("qol.unitstatustimers", false);
            Core.settings.put("qol.unititemcounts", false);
            Core.settings.put("qol.turretranges", false);
            Core.settings.put("qol.enemyturretranges", false);
            Core.settings.put("qol.enemyhoverinfo", false);
            Core.settings.put("qol.buildprogress", false);
            Core.settings.put("qol.logiclinks", false);
            Core.settings.put("qol.logicvarmaxrows", 0);
            Core.settings.put("qol.logicvarfontpct", 100);
            Core.settings.put("qol.damagepopup", false);
            Core.settings.put("qol.damagepopupmin", 10);
            Core.settings.put("qol.coreitemrates", false);
            Core.settings.put("qol.wavepreview", false);
            Core.settings.put("qol.consumeitembars", false);
            Core.settings.put("qol.liquidbardetails", false);
            Core.settings.put("qol.compactpowerdisplay", false);
            Core.settings.put("qol.balancedaudio", false);
            Core.settings.put("qol.muteonbackground", false);
            Core.settings.put("qol.flashtaskbaronend", false);
            Core.settings.put("qol.buildinghealthbarnumbers", false);
            Core.settings.put("qol.unititembar", false);
            Core.settings.put("hidedecorativeblocks", false);
        }
    }

    public static WaveSummary summarizeWave(Seq<SpawnGroup> spawns, int wave){
        WaveSummary out = new WaveSummary();
        if(spawns == null || spawns.isEmpty()) return out;

        ObjectIntMap<UnitType> counts = new ObjectIntMap<>();
        for(int i = 0; i < spawns.size; i++){
            SpawnGroup group = spawns.get(i);
            if(group == null || group.type == null) continue;
            int spawned = group.getSpawned(wave);
            if(spawned <= 0) continue;

            counts.increment(group.type, 0, spawned);
            out.totalUnits += spawned;

            float shield = group.getShield(wave);
            float hpMult = group.effect != null ? group.effect.healthMultiplier : 1f;
            if(group.effect == StatusEffects.boss){
                out.hasBoss = true;
            }
            out.totalHp += spawned * group.type.health * hpMult;
            out.totalShield += spawned * shield;
        }

        for(ObjectIntMap.Entry<UnitType> entry : counts.entries()){
            out.groups.add(new UnitCount(entry.key, entry.value));
        }
        out.groups.sort((a, b) -> Float.compare(b.type.health * b.count, a.type.health * a.count));
        return out;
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

        public UnitCount(UnitType type, int count){
            this.type = type;
            this.count = count;
        }
    }
}
