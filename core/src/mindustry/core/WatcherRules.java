package mindustry.core;

import arc.*;
import arc.audio.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import arc.util.serialization.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.GameState.*;
import mindustry.core.SidebarAlerts.*;
import mindustry.entities.*;
import mindustry.game.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.net.*;
import mindustry.type.*;
import mindustry.watcher.*;
import mindustry.world.*;
import mindustry.world.blocks.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.logic.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.sandbox.*;
import mindustry.world.blocks.storage.*;

import java.util.*;
import java.util.concurrent.*;

import static mindustry.Vars.*;

/**
 * Rule engine for Active Watchers (Triggers → Actions) inside the Left Command Sidebar.
 * Supports built-in editable rules, 8 custom trigger categories (including multiplayer player behavior
 * and mass-overwriting detection), combinable actions (including host-only player moderation),
 * and Schmitt-trigger hysteresis (trigger + relief thresholds without artificial cooldown timers).
 */
public class WatcherRules{
    public static final String SETTINGS_KEY = "qol.watcherrules";
    public static final String EXAMPLES_SEEDED_KEY = "qol.watcherexamplesseeded";
    private static final long MIN_CHAT_ACTION_INTERVAL_MS = 5000L;
    private static final float CRYO_CHECK_RADIUS = 5f * Vars.tilesize;

    public enum TriggerType{
        // Built-in rules (8)
        builtinCoreAttack(true, "Core Under Attack", false),
        builtinPowerDeficit(true, "Power Deficit", false),
        builtinCoreItemEmpty(true, "Core Item Empty", true),
        builtinReactorExplosion(true, "Reactor Explosion", true),
        builtinBlocksDestroyed(true, "Blocks Destroyed", true),
        builtinPlayerPing(true, "Player Pings", true),
        builtinServerOverlayBlocked(true, "Overlay Blocked", true),
        builtinEffectDedupEmergency(true, "Effect Dedup Limit", false),

        // Custom rules (8 categories)
        coreItemAmount(false, "Core Item Amount", false),
        coreItemRate(false, "Core Item Rate/s", false),
        powerBatteryPct(false, "Power Battery %", false),
        powerNetRate(false, "Power Net Rate/s", false),
        powerSatisfactionPct(false, "Power Satisfaction %", false),
        unitCount(false, "Unit Count", false),
        waveReached(false, "Wave Reached", true),
        waveTimer(false, "Wave Timer (s)", false),
        reactorDanger(false, "Reactor Danger", false),
        turretNoAmmo(false, "Turret Out of Ammo", false),
        chatKeyword(false, "Chat Keyword", true),
        mpMassDeconstruct(false, "MP: Mass Deconstruct", true),
        mpDangerousReactor(false, "MP: Dangerous Reactor", true),
        mpWatchedPlayer(false, "MP: Watched Player", true),
        mpSuspiciousTamper(false, "MP: Tamper / Overwrite", true);

        public final boolean builtIn;
        public final String label;
        public final boolean discreteEvent;

        TriggerType(boolean builtIn, String label, boolean discreteEvent){
            this.builtIn = builtIn;
            this.label = label;
            this.discreteEvent = discreteEvent;
        }

        public boolean isMultiplayerBehavior(){
            return this == mpMassDeconstruct || this == mpDangerousReactor || this == mpWatchedPlayer || this == mpSuspiciousTamper;
        }

        public boolean isSystemOnly(){
            return this == builtinServerOverlayBlocked || this == builtinEffectDedupEmergency;
        }

        public boolean supportsLocation(){
            return switch(this){
                case chatKeyword, waveReached, waveTimer,
                     powerBatteryPct, powerNetRate, powerSatisfactionPct,
                     builtinServerOverlayBlocked, builtinEffectDedupEmergency -> false;
                default -> true;
            };
        }

        public boolean supportsCombine(){
            return this.discreteEvent && !isSystemOnly();
        }

        public boolean supportsAlways(){
            return switch(this){
                case unitCount, coreItemAmount, coreItemRate,
                     powerBatteryPct, powerNetRate, powerSatisfactionPct,
                     waveTimer -> true;
                default -> false;
            };
        }
    }

    public enum CompareOp{
        lt("<"),
        lte("<="),
        gt(">"),
        gte(">="),
        always("Always");

        public final String symbol;

        CompareOp(String symbol){
            this.symbol = symbol;
        }
    }

    public enum SoundCue{
        chat("Chat"),
        alert("Click"),
        unlock("Unlock"),
        wave("Wave");

        public final String label;

        SoundCue(String label){
            this.label = label;
        }

        public @Nullable Sound resolve(){
            return switch(this){
                case chat -> Sounds.uiChat;
                case alert -> Sounds.uiButton;
                case unlock -> Sounds.uiUnlock;
                case wave -> Sounds.waveSpawn;
            };
        }
    }

    public enum HostPlayerAction{
        none("None"),
        kick("Kick Player (Host)"),
        ban("Ban Player (Host)"),
        team0("Switch to Team 0 (Host)");

        public final String label;

        HostPlayerAction(String label){
            this.label = label;
        }
    }

    /** Conditions under which a newer notification overwrites an older one (with flash sweep). */
    public enum CombineMode{
        never("Never"),
        always("Always"),
        sameSource("Same Target"),
        nearby("Nearby"),
        withinTime("Within Time");

        public final String label;

        CombineMode(String label){
            this.label = label;
        }
    }

    public static class WatcherRule{
        public static final String DEFAULT_CHAT_TEMPLATE = "[Watcher] {name}: {detail}";

        public String id;
        public boolean builtIn;
        public String groupId = "";
        public String name = "";
        public boolean customName = false;
        public int scalePct = 100;
        public boolean defaultEnabled = true;
        public boolean enabled = true;

        public String resolveGroupId(){
            if(triggerType != null && triggerType.isSystemOnly()) return WatcherGroup.ID_SYSTEM;
            if(builtIn) return WatcherGroup.ID_BUILTIN;
            if(groupId != null && !groupId.trim().isEmpty()) return groupId.trim();
            return WatcherGroup.ID_CUSTOM;
        }

        public String resolvedNotifColorHex(){
            String norm = mindustry.ui.sidebar.SidebarTheme.normalizeHex6(notifyColor);
            return norm != null ? norm : mindustry.ui.sidebar.SidebarTheme.defaultHexForSeverity(notifySeverity);
        }

        public arc.graphics.Color resolveNotifColor(){
            return mindustry.ui.sidebar.SidebarTheme.parseNotifColor(
                notifyColor,
                mindustry.ui.sidebar.SidebarTheme.alertSeverityColor(notifySeverity)
            );
        }

        public float scale(){
            return Mathf.clamp(scalePct, 80, 140) / 100f;
        }
        public boolean sessionOnly = false;
        public boolean oneShot = false;

        public TriggerType triggerType = TriggerType.coreItemAmount;
        public CompareOp compareOp = CompareOp.lt;
        public float triggerValue = 500f;
        public float reliefValue = 575f;
        public float secondaryValue = 10f;
        public float secondaryRelief = 15f;
        public String targetName = "";
        public boolean flagA = true;
        public boolean flagB = true;

        public boolean actionNotify = true;
        public Severity notifySeverity = Severity.warning;
        /** 6-char RGB hex color for the notification ribbon/stripe/title; null derives from default preset. */
        public @Nullable String notifyColor = null;
        public CombineMode combineMode = CombineMode.always;
        public float combineParam = 60f;
        public boolean actionSound = false;
        public SoundCue soundCue = SoundCue.chat;
        public boolean actionFlashTaskbar = false;
        public boolean actionAutoPause = false;
        public boolean actionSnapshot = false;
        public boolean actionAutoPan = false;
        public boolean actionSendChat = false;
        public String chatMessage = "";
        public boolean chatTeamOnly = true;
        public HostPlayerAction hostPlayerAction = HostPlayerAction.none;

        // Transient runtime state
        public transient boolean triggered = false;
        public transient long lastTriggeredMillis = 0L;
        public transient String lastDetail = "";
        public transient boolean hasLastLocation = false;
        public transient float lastWorldX = 0f;
        public transient float lastWorldY = 0f;
        public transient int fireCount = 0;
        public transient long lastChatSentMillis = 0L;
        public transient int lastCheckedWave = -1;
        transient @Nullable String cachedTargetKey = null;
        transient @Nullable Seq<Item> cachedTargetItems = null;
        transient @Nullable Seq<UnitType> cachedTargetUnits = null;
        transient @Nullable Block cachedTargetBlock = null;
        transient boolean cachedTargetBlockResolved = false;

        public WatcherRule copy(){
            WatcherRule r = new WatcherRule();
            r.id = id;
            r.builtIn = builtIn;
            r.groupId = groupId;
            r.name = name;
            r.customName = customName;
            r.scalePct = scalePct;
            r.defaultEnabled = defaultEnabled;
            r.enabled = enabled;
            r.sessionOnly = sessionOnly;
            r.oneShot = oneShot;
            r.triggerType = triggerType;
            r.compareOp = compareOp;
            r.triggerValue = triggerValue;
            r.reliefValue = reliefValue;
            r.secondaryValue = secondaryValue;
            r.secondaryRelief = secondaryRelief;
            r.targetName = targetName;
            r.flagA = flagA;
            r.flagB = flagB;
            r.actionNotify = actionNotify;
            r.notifySeverity = notifySeverity;
            r.notifyColor = notifyColor;
            r.combineMode = combineMode;
            r.combineParam = combineParam;
            r.actionSound = actionSound;
            r.soundCue = soundCue;
            r.actionFlashTaskbar = actionFlashTaskbar;
            r.actionAutoPause = actionAutoPause;
            r.actionSnapshot = actionSnapshot;
            r.actionAutoPan = actionAutoPan;
            r.actionSendChat = actionSendChat;
            r.chatMessage = chatMessage;
            r.chatTeamOnly = chatTeamOnly;
            r.hostPlayerAction = hostPlayerAction;
            return r;
        }

        public boolean isAlwaysTracker(){
            return triggerType.supportsAlways() && compareOp == CompareOp.always;
        }

        public boolean contentEquals(@Nullable WatcherRule o){
            if(o == null) return false;
            return Objects.equals(name, o.name)
                && Objects.equals(resolveGroupId(), o.resolveGroupId())
                && customName == o.customName
                && scalePct == o.scalePct
                && defaultEnabled == o.defaultEnabled
                && sessionOnly == o.sessionOnly
                && oneShot == o.oneShot
                && triggerType == o.triggerType
                && compareOp == o.compareOp
                && Math.abs(triggerValue - o.triggerValue) < 0.0001f
                && Math.abs(reliefValue - o.reliefValue) < 0.0001f
                && Math.abs(secondaryValue - o.secondaryValue) < 0.0001f
                && Math.abs(secondaryRelief - o.secondaryRelief) < 0.0001f
                && Objects.equals(targetName, o.targetName)
                && flagA == o.flagA
                && flagB == o.flagB
                && actionNotify == o.actionNotify
                && notifySeverity == o.notifySeverity
                && java.util.Objects.equals(resolvedNotifColorHex(), o.resolvedNotifColorHex())
                && combineMode == o.combineMode
                && Math.abs(combineParam - o.combineParam) < 0.0001f
                && actionSound == o.actionSound
                && soundCue == o.soundCue
                && actionFlashTaskbar == o.actionFlashTaskbar
                && actionAutoPause == o.actionAutoPause
                && actionSnapshot == o.actionSnapshot
                && actionAutoPan == o.actionAutoPan
                && actionSendChat == o.actionSendChat
                && Objects.equals(chatMessage, o.chatMessage)
                && chatTeamOnly == o.chatTeamOnly
                && hostPlayerAction == o.hostPlayerAction;
        }

        public String conditionSummaryText(){
            return switch(triggerType){
                case builtinPowerDeficit -> ForkQoL.powerAlertWarnSec <= 0
                    ? "Blackout / brownout only"
                    : "Warn " + Math.round(ForkQoL.powerAlertWarnSec) + "s before blackout";
                case builtinCoreAttack -> "Core takes damage";
                case builtinCoreItemEmpty -> "Core item hits 0";
                case builtinReactorExplosion -> "Reactor explodes";
                case builtinBlocksDestroyed -> "Allied blocks destroyed";
                case builtinPlayerPing -> "Player location ping";
                case builtinServerOverlayBlocked -> "Server overlay blocked";
                case builtinEffectDedupEmergency -> "Effect dedup sustained";
                case coreItemAmount -> compareOp == CompareOp.always
                    ? "Always \u00B7 " + displayItemNames(targetName)
                    : displayItemNames(targetName) + " " + compareOp.symbol + " " + fmtNum(triggerValue);
                case coreItemRate -> compareOp == CompareOp.always
                    ? "Always \u00B7 " + displayItemNames(targetName) + " rate"
                    : displayItemNames(targetName) + " rate " + compareOp.symbol + " " + fmtNum(triggerValue) + "/s";
                case powerBatteryPct -> compareOp == CompareOp.always
                    ? "Always \u00B7 Battery %"
                    : "Battery " + compareOp.symbol + " " + fmtNum(triggerValue) + "%";
                case powerNetRate -> compareOp == CompareOp.always
                    ? "Always \u00B7 Net power"
                    : "Net power " + compareOp.symbol + " " + fmtNum(triggerValue) + "/s";
                case powerSatisfactionPct -> compareOp == CompareOp.always
                    ? "Always \u00B7 Satisfaction %"
                    : "Satisfaction " + compareOp.symbol + " " + fmtNum(triggerValue) + "%";
                case unitCount -> compareOp == CompareOp.always
                    ? "Always \u00B7 " + (flagA ? "Enemy " : "Ally ") + displayUnitNames(targetName)
                    : (flagA ? "Enemy " : "Ally ") + displayUnitNames(targetName) + " " + compareOp.symbol + " " + fmtNum(triggerValue);
                case waveReached -> flagA ? ("Every " + Math.max(1, Math.round(triggerValue)) + " waves") : ("Wave >= " + Math.max(1, Math.round(triggerValue)));
                case waveTimer -> compareOp == CompareOp.always
                    ? "Always \u00B7 Wave timer"
                    : "Next wave <= " + fmtNum(triggerValue) + "s";
                case reactorDanger -> "Cryo < " + fmtNum(triggerValue) + "% or Heat > " + fmtNum(secondaryValue) + "%";
                case turretNoAmmo -> displayBlockName(targetName) + " empty >= " + Math.max(1, Math.round(triggerValue));
                case chatKeyword -> {
                    String kw = targetName == null ? "" : targetName.trim();
                    if(kw.isEmpty()) yield flagA ? "Chat mentions my name" : "Chat keyword (none)";
                    yield "Chat contains \"" + kw + "\"" + (flagA ? " or name" : "");
                }
                case mpMassDeconstruct -> "Break >= " + Math.max(1, Math.round(triggerValue)) + " / " + fmtNum(secondaryValue) + "s";
                case mpDangerousReactor -> "Reactor <= " + fmtNum(triggerValue) + "t from core" + (flagA ? " / no cryo" : "");
                case mpWatchedPlayer -> "Player: " + (targetName == null || targetName.isEmpty() ? "any" : targetName);
                case mpSuspiciousTamper -> "Tamper >= " + Math.max(1, Math.round(triggerValue)) + " / " + fmtNum(secondaryValue) + "s";
            };
        }

        public @Nullable TextureRegion resolveSpriteIcon(){
            TextureRegion reg = switch(triggerType){
                case coreItemAmount, coreItemRate -> {
                    Seq<Item> items = findItems(targetName);
                    yield !items.isEmpty() ? items.first().uiIcon : null;
                }
                case unitCount -> {
                    Seq<UnitType> units = findUnitTypes(targetName);
                    yield !units.isEmpty() ? units.first().uiIcon : null;
                }
                case turretNoAmmo -> {
                    Block b = findBlock(targetName);
                    yield b != null ? b.uiIcon : null;
                }
                case reactorDanger, mpDangerousReactor -> Blocks.thoriumReactor != null ? Blocks.thoriumReactor.uiIcon : null;
                default -> null;
            };
            return reg != null && reg.found() ? reg : null;
        }

        public static String displayItemNames(@Nullable String name){
            if(name == null || name.trim().isEmpty()) return "Any item";
            Seq<Item> items = findItems(name);
            if(items.isEmpty()) return name.trim();
            StringBuilder sb = new StringBuilder();
            int shown = Math.min(2, items.size);
            for(int i = 0; i < shown; i++){
                if(i > 0) sb.append(", ");
                Item it = items.get(i);
                sb.append(it.localizedName != null ? it.localizedName : it.name);
            }
            if(items.size > shown){
                sb.append(" +").append(items.size - shown);
            }
            return sb.toString();
        }

        public static String displayUnitNames(@Nullable String name){
            if(name == null || name.trim().isEmpty()) return "units";
            Seq<UnitType> units = findUnitTypes(name);
            if(units.isEmpty()) return name.trim();
            StringBuilder sb = new StringBuilder();
            int shown = Math.min(2, units.size);
            for(int i = 0; i < shown; i++){
                if(i > 0) sb.append(", ");
                UnitType u = units.get(i);
                sb.append(u.localizedName != null ? u.localizedName : u.name);
            }
            if(units.size > shown){
                sb.append(" +").append(units.size - shown);
            }
            return sb.toString();
        }

        private static String displayBlockName(@Nullable String name){
            if(name == null || name.trim().isEmpty()) return "Any turret";
            Block b = findBlock(name);
            return b != null && b.localizedName != null ? b.localizedName : name.trim();
        }

        public String summaryText(){
            String trig = switch(triggerType){
                case builtinPowerDeficit -> "Battery drain <= " + Math.round(ForkQoL.powerAlertWarnSec) + "s";
                case builtinCoreAttack -> "Core takes damage";
                case builtinCoreItemEmpty -> "Core item hits 0";
                case builtinReactorExplosion -> "Reactor explodes";
                case builtinBlocksDestroyed -> "Allied blocks destroyed";
                case builtinPlayerPing -> "Player location ping";
                case builtinServerOverlayBlocked -> "Server overlay blocked";
                case builtinEffectDedupEmergency -> "Effect dedup sustained";
                case coreItemAmount -> (targetName.isEmpty() ? "Any item" : targetName) + " " + compareOp.symbol + " " + fmtNum(triggerValue) + " (rel " + fmtNum(reliefValue) + ")";
                case coreItemRate -> (targetName.isEmpty() ? "Any item" : targetName) + " rate " + compareOp.symbol + " " + fmtNum(triggerValue) + "/s";
                case powerBatteryPct -> "Battery " + compareOp.symbol + " " + fmtNum(triggerValue) + "% (rel " + fmtNum(reliefValue) + "%)";
                case powerNetRate -> "Net power " + compareOp.symbol + " " + fmtNum(triggerValue) + "/s";
                case powerSatisfactionPct -> "Satisfaction " + compareOp.symbol + " " + fmtNum(triggerValue) + "%";
                case unitCount -> (flagA ? "Enemy " : "Ally ") + (targetName.isEmpty() ? "units" : targetName) + " " + compareOp.symbol + " " + fmtNum(triggerValue);
                case waveReached -> flagA ? ("Every " + Math.max(1, Math.round(triggerValue)) + " waves") : ("Wave >= " + Math.max(1, Math.round(triggerValue)));
                case waveTimer -> "Next wave <= " + fmtNum(triggerValue) + "s";
                case reactorDanger -> "Reactor cryo < " + fmtNum(triggerValue) + "% or heat > " + fmtNum(secondaryValue) + "%";
                case turretNoAmmo -> (targetName.isEmpty() ? "Any turret" : targetName) + " empty >= " + Math.max(1, Math.round(triggerValue));
                case chatKeyword -> "Chat contains \"" + (flagA && targetName.isEmpty() ? "my name" : targetName) + "\"";
                case mpMassDeconstruct -> "Break >= " + Math.max(1, Math.round(triggerValue)) + " in " + fmtNum(secondaryValue) + "s";
                case mpDangerousReactor -> "Reactor <= " + fmtNum(triggerValue) + "t from core" + (flagA ? " or no cryo" : "");
                case mpWatchedPlayer -> "Player \"" + (targetName.isEmpty() ? "any" : targetName) + "\" activity";
                case mpSuspiciousTamper -> "Tamper/overwrite >= " + Math.max(1, Math.round(triggerValue)) + " in " + fmtNum(secondaryValue) + "s";
            };
            StringBuilder acts = new StringBuilder();
            if(actionNotify) acts.append("Notify");
            if(actionSound) appendAct(acts, "Sound");
            if(actionFlashTaskbar) appendAct(acts, "Flash");
            if(actionAutoPause) appendAct(acts, "Pause");
            if(actionSnapshot) appendAct(acts, "Snap");
            if(actionAutoPan) appendAct(acts, "Pan");
            if(actionSendChat) appendAct(acts, "Chat");
            if(hostPlayerAction != HostPlayerAction.none) appendAct(acts, hostPlayerAction.name().toUpperCase(Locale.ROOT));
            if(oneShot) appendAct(acts, "1-shot");
            return trig + (acts.length() > 0 ? "  ->  " + acts : "");
        }

        private static void appendAct(StringBuilder sb, String s){
            if(sb.length() > 0) sb.append(", ");
            sb.append(s);
        }

        private static String fmtNum(float v){
            return Strings.autoFixed(v, 1);
        }
    }

    public final Seq<WatcherRule> rules = new Seq<>();
    public final Seq<WatcherGroup> groups = new Seq<>();
    public final TamperDetector tamper = new TamperDetector();
    private final UnitMetricsEvaluator unitEvaluator = new UnitMetricsEvaluator();
    private final ObjectMap<String, WatcherRule> builtInMap = new ObjectMap<>();
    private int version = 1;
    private boolean loaded = false;

    private final IntMap<Integer> lastCoreItems = new IntMap<>();
    private final IntMap<Float> coreItemRates = new IntMap<>();

    public int version(){
        return version;
    }

    public void bumpVersion(){
        version++;
    }

    public void ensureLoaded(){
        if(!loaded){
            load();
        }
    }

    // ---- Hysteresis math (pure & unit-testable) ----

    /**
     * Schmitt-trigger hysteresis evaluator. No cooldown timer needed:
     * once triggered, the rule stays active until the value crosses {@code reliefVal}.
     */
    public static boolean evaluateHysteresis(boolean currentlyTriggered, float value, CompareOp op, float triggerVal, float reliefVal){
        return switch(op){
            case lt -> {
                float rel = Math.max(triggerVal, reliefVal);
                yield currentlyTriggered ? value < rel : value < triggerVal;
            }
            case lte -> {
                float rel = Math.max(triggerVal, reliefVal);
                yield currentlyTriggered ? value < rel : value <= triggerVal;
            }
            case gt -> {
                float rel = Math.min(triggerVal, reliefVal);
                yield currentlyTriggered ? value > rel : value > triggerVal;
            }
            case gte -> {
                float rel = Math.min(triggerVal, reliefVal);
                yield currentlyTriggered ? value > rel : value >= triggerVal;
            }
            case always -> true;
        };
    }

    /** Multi-unit hysteresis: true ONLY when every selected unit count satisfies the threshold. */
    public static boolean evaluateAllUnitsHysteresis(boolean currentlyTriggered, int[] counts, CompareOp op, float triggerVal, float reliefVal){
        if(op == CompareOp.always) return true;
        if(counts == null || counts.length == 0) return false;
        for(int c : counts){
            if(!evaluateHysteresis(currentlyTriggered, c, op, triggerVal, reliefVal)){
                return false;
            }
        }
        return true;
    }

    /** Multi-item hysteresis: true ONLY when every selected value satisfies the threshold. */
    public static boolean evaluateAllFloatsHysteresis(boolean currentlyTriggered, float[] values, CompareOp op, float triggerVal, float reliefVal){
        if(op == CompareOp.always) return true;
        if(values == null || values.length == 0) return false;
        for(float v : values){
            if(!evaluateHysteresis(currentlyTriggered, v, op, triggerVal, reliefVal)){
                return false;
            }
        }
        return true;
    }

    public static float suggestReliefValue(CompareOp op, float triggerVal){
        float delta = Math.abs(triggerVal) < 20f ? 5f : Math.abs(triggerVal) * 0.15f;
        return switch(op){
            case lt, lte -> triggerVal + delta;
            case gt, gte -> triggerVal - delta;
            case always -> triggerVal;
        };
    }

    /** Schmitt-trigger hysteresis for reactor cryo/heat danger (prevents flickering near thresholds). */
    public static boolean evaluateReactorDangerHysteresis(
        boolean currentlyTriggered,
        float minCryoPct,
        float maxHeatPct,
        float cryoTrig,
        float cryoRelief,
        float heatTrig,
        float heatRelief
    ){
        float cRel = Math.max(cryoTrig, cryoRelief);
        float hRel = Math.min(heatTrig, heatRelief);
        if(!currentlyTriggered){
            return minCryoPct < cryoTrig || maxHeatPct > heatTrig;
        }
        return minCryoPct < cRel || maxHeatPct > hRel;
    }

    /** Quick starter templates for the New Watcher editor. */
    public static WatcherRule createPreset(String presetKey){
        WatcherRule r = new WatcherRule();
        r.actionNotify = true;
        r.combineMode = CombineMode.always;
        r.combineParam = 60f;
        switch(presetKey){
            case "reactor" -> {
                r.name = "Thorium Meltdown";
                r.triggerType = TriggerType.reactorDanger;
                r.triggerValue = 20f;
                r.reliefValue = 30f;
                r.secondaryValue = 40f;
                r.secondaryRelief = 30f;
                r.notifySeverity = Severity.critical;
                r.actionSound = true;
                r.soundCue = SoundCue.wave;
                r.actionAutoPan = true;
            }
            case "silicon" -> {
                r.name = "Low Silicon";
                r.triggerType = TriggerType.coreItemAmount;
                r.targetName = "silicon";
                r.compareOp = CompareOp.lt;
                r.triggerValue = 500f;
                r.reliefValue = 575f;
                r.notifySeverity = Severity.warning;
                r.actionSound = true;
                r.soundCue = SoundCue.chat;
            }
            case "wave" -> {
                r.name = "Pre-Wave Snapshot";
                r.triggerType = TriggerType.waveTimer;
                r.compareOp = CompareOp.lte;
                r.triggerValue = 15f;
                r.reliefValue = 25f;
                r.notifySeverity = Severity.info;
                r.actionSnapshot = true;
                r.actionNotify = true;
            }
            case "mention" -> {
                r.name = "Chat Mention";
                r.triggerType = TriggerType.chatKeyword;
                r.targetName = "";
                r.flagA = true;
                r.notifySeverity = Severity.info;
                r.actionSound = true;
                r.soundCue = SoundCue.chat;
                r.actionFlashTaskbar = true;
                r.combineMode = CombineMode.never;
            }
            case "griefer" -> {
                r.name = "Griefer Watch";
                r.triggerType = TriggerType.mpMassDeconstruct;
                r.triggerValue = 6f;
                r.secondaryValue = 10f;
                r.notifySeverity = Severity.critical;
                r.actionSound = true;
                r.soundCue = SoundCue.unlock;
                r.combineMode = CombineMode.sameSource;
            }
            default -> {
                r.name = "Low Silicon";
                r.triggerType = TriggerType.coreItemAmount;
                r.targetName = "silicon";
                r.compareOp = CompareOp.lt;
                r.triggerValue = 500f;
                r.reliefValue = 575f;
                r.notifySeverity = Severity.warning;
            }
        }
        return r;
    }

    /** Pre-seeded starter example Custom Watchers (all default OFF so they never spam). */
    public static Seq<WatcherRule> createExampleRules(){
        Seq<WatcherRule> list = new Seq<>();

        WatcherRule fleet = new WatcherRule();
        fleet.id = "example.supportFleet";
        fleet.name = "Support Fleet";
        fleet.customName = false;
        fleet.defaultEnabled = false;
        fleet.enabled = false;
        fleet.triggerType = TriggerType.unitCount;
        fleet.flagA = false;
        fleet.targetName = "poly,mega";
        fleet.compareOp = CompareOp.always;
        fleet.notifySeverity = Severity.info;
        fleet.actionNotify = true;
        list.add(fleet);

        WatcherRule lowRes = createPreset("silicon");
        lowRes.id = "example.lowResources";
        lowRes.name = "Low Silicon & Graphite";
        lowRes.targetName = "silicon,graphite";
        lowRes.defaultEnabled = false;
        lowRes.enabled = false;
        list.add(lowRes);

        WatcherRule rx = createPreset("reactor");
        rx.id = "example.thoriumGuard";
        rx.defaultEnabled = false;
        rx.enabled = false;
        list.add(rx);

        WatcherRule grief = createPreset("griefer");
        grief.id = "example.grieferWatch";
        grief.defaultEnabled = false;
        grief.enabled = false;
        list.add(grief);

        return list;
    }

    // ---- Built-in rules & persistence ----

    private void ensureBuiltInDefaults(){
        addBuiltInIfMissing("builtin.coreAttack", TriggerType.builtinCoreAttack, "Core Under Attack", Severity.critical, true);
        WatcherRule pwr = addBuiltInIfMissing("builtin.powerDeficit", TriggerType.builtinPowerDeficit, "Power Deficit", Severity.warning, true);
        pwr.triggerValue = ForkQoL.powerAlertWarnSec;
        WatcherRule ce = addBuiltInIfMissing("builtin.coreItemEmpty", TriggerType.builtinCoreItemEmpty, "Core Item Empty", Severity.warning, true);
        ce.combineMode = CombineMode.always;
        WatcherRule rx = addBuiltInIfMissing("builtin.reactorExplosion", TriggerType.builtinReactorExplosion, "Reactor Explosion", Severity.critical, true);
        rx.combineMode = CombineMode.nearby;
        rx.combineParam = 14f;
        WatcherRule bd = addBuiltInIfMissing("builtin.blocksDestroyed", TriggerType.builtinBlocksDestroyed, "Blocks Destroyed", Severity.warning, true);
        bd.combineMode = CombineMode.nearby;
        bd.combineParam = 14f;
        WatcherRule ping = addBuiltInIfMissing("builtin.playerPing", TriggerType.builtinPlayerPing, "Player Pings", Severity.info, true);
        ping.combineMode = CombineMode.sameSource;
        addBuiltInIfMissing("builtin.serverOverlayBlocked", TriggerType.builtinServerOverlayBlocked, "Overlay Blocked", Severity.info, true);
        addBuiltInIfMissing("builtin.effectDedupEmergency", TriggerType.builtinEffectDedupEmergency, "Effect Dedup Limit", Severity.warning, true);
    }

    private WatcherRule addBuiltInIfMissing(String id, TriggerType type, String name, Severity sev, boolean defaultFlash){
        WatcherRule existing = builtInMap.get(id);
        if(existing != null) return existing;
        WatcherRule r = new WatcherRule();
        r.id = id;
        r.builtIn = true;
        r.triggerType = type;
        r.name = name;
        r.defaultEnabled = true;
        r.enabled = true;
        r.actionNotify = true;
        r.notifySeverity = sev;
        r.actionFlashTaskbar = defaultFlash && sev == Severity.critical;
        rules.add(r);
        builtInMap.put(id, r);
        return r;
    }

    /** Returns a fresh factory-default copy of a built-in Watcher rule. */
    public static @Nullable WatcherRule createBuiltInDefault(TriggerType tt){
        if(!tt.builtIn) return null;
        WatcherRule r = new WatcherRule();
        r.builtIn = true;
        r.triggerType = tt;
        r.defaultEnabled = true;
        r.enabled = true;
        r.actionNotify = true;
        switch(tt){
            case builtinCoreAttack -> {
                r.id = "builtin.coreAttack";
                r.name = "Core Under Attack";
                r.notifySeverity = Severity.critical;
                r.actionFlashTaskbar = true;
            }
            case builtinPowerDeficit -> {
                r.id = "builtin.powerDeficit";
                r.name = "Power Deficit";
                r.notifySeverity = Severity.warning;
                r.triggerValue = 60f;
            }
            case builtinCoreItemEmpty -> {
                r.id = "builtin.coreItemEmpty";
                r.name = "Core Item Empty";
                r.notifySeverity = Severity.warning;
                r.combineMode = CombineMode.always;
            }
            case builtinReactorExplosion -> {
                r.id = "builtin.reactorExplosion";
                r.name = "Reactor Explosion";
                r.notifySeverity = Severity.critical;
                r.actionFlashTaskbar = true;
                r.combineMode = CombineMode.nearby;
                r.combineParam = 14f;
            }
            case builtinBlocksDestroyed -> {
                r.id = "builtin.blocksDestroyed";
                r.name = "Blocks Destroyed";
                r.notifySeverity = Severity.warning;
                r.combineMode = CombineMode.nearby;
                r.combineParam = 14f;
            }
            case builtinPlayerPing -> {
                r.id = "builtin.playerPing";
                r.name = "Player Pings";
                r.notifySeverity = Severity.info;
                r.combineMode = CombineMode.sameSource;
            }
            case builtinServerOverlayBlocked -> {
                r.id = "builtin.serverOverlayBlocked";
                r.name = "Overlay Blocked";
                r.notifySeverity = Severity.info;
            }
            case builtinEffectDedupEmergency -> {
                r.id = "builtin.effectDedupEmergency";
                r.name = "Effect Dedup Limit";
                r.notifySeverity = Severity.warning;
            }
            default -> {
                return null;
            }
        }
        return r;
    }

    public @Nullable WatcherRule getBuiltIn(AlertKind kind){
        ensureLoaded();
        return switch(kind){
            case coreAttack -> builtInMap.get("builtin.coreAttack");
            case powerDeficit -> builtInMap.get("builtin.powerDeficit");
            case coreItemEmpty -> builtInMap.get("builtin.coreItemEmpty");
            case reactorExplosion -> builtInMap.get("builtin.reactorExplosion");
            case blocksDestroyed -> builtInMap.get("builtin.blocksDestroyed");
            case playerPing -> builtInMap.get("builtin.playerPing");
            case serverOverlayBlocked -> builtInMap.get("builtin.serverOverlayBlocked");
            case effectDedupEmergency -> builtInMap.get("builtin.effectDedupEmergency");
            default -> null;
        };
    }

    public boolean isBuiltInEnabled(AlertKind kind){
        WatcherRule r = getBuiltIn(kind);
        return r == null || isRuleEffectivelyEnabled(r);
    }

    public @Nullable WatcherRule findRuleById(@Nullable String id){
        if(id == null || id.isEmpty()) return null;
        ensureLoaded();
        WatcherRule bi = builtInMap.get(id);
        if(bi != null) return bi;
        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(id.equals(r.id)) return r;
        }
        return null;
    }

    public @Nullable WatcherGroup getGroup(@Nullable String groupId){
        ensureLoaded();
        return WatcherGroup.findById(groups, groupId);
    }

    public boolean isGroupEnabled(@Nullable String groupId){
        WatcherGroup g = getGroup(groupId);
        return g == null || g.enabled;
    }

    /** True iff BOTH the rule's own toggle AND its owning group's master switch are enabled. */
    public boolean isRuleEffectivelyEnabled(@Nullable WatcherRule rule){
        if(rule == null || !rule.enabled) return false;
        return isGroupEnabled(rule.resolveGroupId());
    }

    public void setRuleEnabled(WatcherRule rule, boolean enabled, @Nullable SidebarAlerts alerts){
        if(rule == null) return;
        rule.enabled = enabled;
        if(!enabled){
            rule.triggered = false;
            reconcileActiveAlerts(alerts);
        }
        version++;
    }

    /** Non-destructive master group gate: silences all rules in the group without altering individual toggles. */
    public void setGroupEnabled(String groupId, boolean enabled, @Nullable SidebarAlerts alerts){
        ensureLoaded();
        WatcherGroup g = WatcherGroup.findById(groups, groupId);
        if(g == null || g.enabled == enabled) return;
        g.enabled = enabled;
        saveGroups();
        if(!enabled){
            reconcileActiveAlerts(alerts);
        }
        version++;
    }

    public void setGroupCollapsed(String groupId, boolean collapsed){
        ensureLoaded();
        WatcherGroup g = WatcherGroup.findById(groups, groupId);
        if(g == null || g.collapsed == collapsed) return;
        g.collapsed = collapsed;
        saveGroups();
        version++;
    }

    public WatcherGroup createCustomGroup(String name){
        ensureLoaded();
        String clean = (name == null || name.trim().isEmpty()) ? "Group" : name.trim();
        String id = "group." + Long.toHexString(Time.millis()) + "." + ThreadLocalRandom.current().nextInt(100, 999);
        WatcherGroup created = new WatcherGroup(id, clean, false, true, false);
        int sysIdx = groups.indexOf(g -> WatcherGroup.ID_SYSTEM.equals(g.id));
        if(sysIdx >= 0){
            groups.insert(sysIdx, created);
        }else{
            groups.add(created);
        }
        saveGroups();
        version++;
        return created;
    }

    public void renameCustomGroup(String groupId, String newName){
        ensureLoaded();
        WatcherGroup g = WatcherGroup.findById(groups, groupId);
        if(g == null || g.builtInGroup) return;
        String clean = newName == null ? "" : newName.trim();
        if(clean.isEmpty() || clean.equals(g.name)) return;
        g.name = clean;
        saveGroups();
        version++;
    }

    public void deleteCustomGroup(String groupId, @Nullable SidebarAlerts alerts){
        ensureLoaded();
        WatcherGroup g = WatcherGroup.findById(groups, groupId);
        if(g == null || g.builtInGroup) return;
        groups.remove(g, true);
        boolean reassigned = false;
        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!r.builtIn && groupId.equals(r.groupId)){
                r.groupId = WatcherGroup.ID_CUSTOM;
                reassigned = true;
            }
        }
        saveGroups();
        if(reassigned) save();
        reconcileActiveAlerts(alerts);
        version++;
    }

    /** Immediately removes any active alerts owned by deleted, disabled, or group-muted rules. */
    public void reconcileActiveAlerts(@Nullable SidebarAlerts alerts){
        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) && r.triggered){
                r.triggered = false;
            }
        }
        if(alerts != null){
            alerts.purgeOrphanedAndDisabledRules(this);
        }
    }

    public void loadGroups(){
        groups.clear();
        String json = Core.settings != null ? Core.settings.getString(WatcherGroup.SETTINGS_KEY, "") : "";
        groups.addAll(WatcherGroup.fromJson(json));
    }

    public void saveGroups(){
        if(Core.settings != null){
            Core.settings.put(WatcherGroup.SETTINGS_KEY, WatcherGroup.toJson(groups));
        }
    }

    public void load(){
        loaded = true;
        rules.clear();
        builtInMap.clear();
        loadGroups();
        ensureBuiltInDefaults();

        if(Core.settings != null){
            String json = Core.settings.getString(SETTINGS_KEY, "");
            if(json != null && !json.isEmpty()){
                loadFromJson(json);
            }
            if(!Core.settings.getBool(EXAMPLES_SEEDED_KEY, false)){
                Seq<WatcherRule> examples = createExampleRules();
                for(int i = 0; i < examples.size; i++){
                    WatcherRule ex = examples.get(i);
                    if(!rules.contains(r -> ex.id.equals(r.id))){
                        rules.add(ex);
                    }
                }
                Core.settings.put(EXAMPLES_SEEDED_KEY, true);
                save();
            }
        }
        version++;
    }

    public void save(){
        if(Core.settings != null){
            Core.settings.put(SETTINGS_KEY, toJson());
        }
        version++;
    }

    public String toJson(){
        Jval arr = Jval.newArray();
        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(r.sessionOnly) continue;
            Jval obj = Jval.newObject();
            obj.put("id", r.id);
            obj.put("builtIn", r.builtIn);
            obj.put("groupId", r.groupId == null ? "" : r.groupId);
            obj.put("name", r.name == null ? "" : r.name);
            obj.put("customName", r.customName);
            obj.put("scalePct", r.scalePct);
            obj.put("defaultEnabled", r.defaultEnabled);
            obj.put("enabled", r.defaultEnabled);
            obj.put("oneShot", r.oneShot);
            obj.put("triggerType", r.triggerType.name());
            obj.put("compareOp", r.compareOp.name());
            obj.put("triggerValue", r.triggerValue);
            obj.put("reliefValue", r.reliefValue);
            obj.put("secondaryValue", r.secondaryValue);
            obj.put("secondaryRelief", r.secondaryRelief);
            obj.put("targetName", r.targetName == null ? "" : r.targetName);
            obj.put("flagA", r.flagA);
            obj.put("flagB", r.flagB);
            obj.put("actionNotify", r.actionNotify);
            obj.put("notifySeverity", r.notifySeverity.name());
            obj.put("notifyColor", r.resolvedNotifColorHex());
            obj.put("combineMode", r.combineMode.name());
            obj.put("combineParam", r.combineParam);
            obj.put("actionSound", r.actionSound);
            obj.put("soundCue", r.soundCue.name());
            obj.put("actionFlashTaskbar", r.actionFlashTaskbar);
            obj.put("actionAutoPause", r.actionAutoPause);
            obj.put("actionSnapshot", r.actionSnapshot);
            obj.put("actionAutoPan", r.actionAutoPan);
            obj.put("actionSendChat", r.actionSendChat);
            obj.put("chatMessage", r.chatMessage == null ? "" : r.chatMessage);
            obj.put("chatTeamOnly", r.chatTeamOnly);
            obj.put("hostPlayerAction", r.hostPlayerAction.name());
            arr.add(obj);
        }
        return arr.toString();
    }

    public void loadFromJson(String json){
        try{
            Jval parsed = Jval.read(json);
            if(!parsed.isArray()) return;
            for(Jval obj : parsed.asArray()){
                if(!obj.isObject()) continue;
                String id = obj.getString("id", "");
                if(id.isEmpty()) continue;
                boolean builtIn = obj.getBool("builtIn", false);
                WatcherRule r = builtIn ? builtInMap.get(id) : null;
                if(builtIn && r == null) continue;
                String rawTrigger = obj.getString("triggerType", "");
                TriggerType parsedTrigger = rawTrigger.isEmpty() ? null : parseEnumOrNull(TriggerType.class, rawTrigger);
                if(!builtIn && !rawTrigger.isEmpty() && parsedTrigger == null) continue;
                if(r == null){
                    r = new WatcherRule();
                    r.id = id;
                    r.builtIn = false;
                    rules.add(r);
                }
                r.groupId = obj.getString("groupId", r.groupId == null ? "" : r.groupId);
                r.name = obj.getString("name", r.name);
                r.customName = obj.getBool("customName", false);
                r.scalePct = Mathf.clamp(obj.getInt("scalePct", 100), 80, 140);
                boolean def = obj.has("defaultEnabled") ? obj.getBool("defaultEnabled", true) : obj.getBool("enabled", true);
                r.defaultEnabled = def;
                r.enabled = def;
                r.oneShot = obj.getBool("oneShot", false);
                if(parsedTrigger != null){
                    r.triggerType = parsedTrigger;
                }
                r.compareOp = parseEnum(CompareOp.class, obj.getString("compareOp", r.compareOp.name()), r.compareOp);
                r.triggerValue = obj.getFloat("triggerValue", r.triggerValue);
                r.reliefValue = obj.getFloat("reliefValue", r.reliefValue);
                r.secondaryValue = obj.getFloat("secondaryValue", r.secondaryValue);
                r.secondaryRelief = obj.getFloat("secondaryRelief", r.secondaryRelief);
                r.targetName = obj.getString("targetName", "");
                r.flagA = obj.getBool("flagA", true);
                r.flagB = obj.getBool("flagB", true);
                r.actionNotify = obj.getBool("actionNotify", true);
                r.notifySeverity = parseEnum(Severity.class, obj.getString("notifySeverity", r.notifySeverity.name()), r.notifySeverity);
                String rawColor = obj.getString("notifyColor", "");
                r.notifyColor = mindustry.ui.sidebar.SidebarTheme.normalizeHex6(rawColor);
                r.combineMode = parseEnum(CombineMode.class, obj.getString("combineMode", r.combineMode.name()), r.combineMode);
                r.combineParam = obj.getFloat("combineParam", r.combineParam);
                r.actionSound = obj.getBool("actionSound", false);
                r.soundCue = parseEnum(SoundCue.class, obj.getString("soundCue", r.soundCue.name()), r.soundCue);
                r.actionFlashTaskbar = obj.getBool("actionFlashTaskbar", false);
                r.actionAutoPause = obj.getBool("actionAutoPause", false);
                r.actionSnapshot = obj.getBool("actionSnapshot", false);
                r.actionAutoPan = obj.getBool("actionAutoPan", false);
                r.actionSendChat = obj.getBool("actionSendChat", false);
                r.chatMessage = obj.getString("chatMessage", "");
                r.chatTeamOnly = obj.getBool("chatTeamOnly", true);
                r.hostPlayerAction = parseEnum(HostPlayerAction.class, obj.getString("hostPlayerAction", r.hostPlayerAction.name()), r.hostPlayerAction);
            }
        }catch(Throwable ignored){
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> cls, String name, E fallback){
        try{
            return Enum.valueOf(cls, name);
        }catch(Throwable e){
            return fallback;
        }
    }

    private static <E extends Enum<E>> @Nullable E parseEnumOrNull(Class<E> cls, String name){
        try{
            return Enum.valueOf(cls, name);
        }catch(Throwable e){
            return null;
        }
    }

    public void upsertRule(WatcherRule rule){
        upsertRule(rule, null);
    }

    public void upsertRule(WatcherRule rule, @Nullable SidebarAlerts alerts){
        ensureLoaded();
        if(rule.id == null || rule.id.isEmpty()){
            rule.id = "custom." + Long.toHexString(Time.millis()) + "." + ThreadLocalRandom.current().nextInt(1000, 9999);
        }
        int idx = rules.indexOf(r -> rule.id.equals(r.id));
        if(idx >= 0){
            WatcherRule prev = rules.get(idx);
            if(prev.defaultEnabled != rule.defaultEnabled){
                rule.enabled = rule.defaultEnabled;
            }
            rules.set(idx, rule);
            if(rule.builtIn) builtInMap.put(rule.id, rule);
        }else{
            rule.enabled = rule.defaultEnabled;
            rules.add(rule);
        }
        if(rule.triggerType == TriggerType.builtinPowerDeficit){
            int warn = Mathf.clamp(Math.round(rule.triggerValue), 0, ForkQoL.POWER_ALERT_ALWAYS);
            ForkQoL.powerAlertWarnSec = warn;
            if(Core.settings != null) Core.settings.put("qol.poweralertwarnsec", warn);
        }
        save();
        if(alerts != null){
            alerts.syncRuleVisuals(rule);
        }
        reconcileActiveAlerts(alerts);
    }

    public void removeRule(String id){
        removeRule(id, null);
    }

    public void removeRule(String id, @Nullable SidebarAlerts alerts){
        ensureLoaded();
        for(int i = rules.size - 1; i >= 0; i--){
            WatcherRule r = rules.get(i);
            if(id.equals(r.id) && !r.builtIn){
                rules.remove(i);
                save();
                reconcileActiveAlerts(alerts);
                return;
            }
        }
    }

    public void onWorldReset(){
        ensureLoaded();
        boolean removed = false;
        for(int i = rules.size - 1; i >= 0; i--){
            WatcherRule r = rules.get(i);
            if(r.sessionOnly){
                rules.remove(i);
                removed = true;
            }else{
                r.enabled = r.defaultEnabled;
                r.triggered = false;
                r.lastDetail = "";
                r.hasLastLocation = false;
                r.lastCheckedWave = -1;
            }
        }
        tamper.reset();
        lastCoreItems.clear();
        coreItemRates.clear();
        if(removed) version++;
    }

    public int enabledCount(){
        ensureLoaded();
        int n = 0;
        for(int i = 0; i < rules.size; i++){
            if(isRuleEffectivelyEnabled(rules.get(i))) n++;
        }
        return n;
    }

    public int triggeredCount(){
        ensureLoaded();
        int n = 0;
        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(isRuleEffectivelyEnabled(r) && r.triggered && !r.triggerType.discreteEvent && !r.isAlwaysTracker()) n++;
        }
        return n;
    }

    /** Safe preview trigger: plays sound and emits a test alert card without pausing, snapshotting, moderating, or consuming one-shot. */
    public void testFireRule(WatcherRule rule, @Nullable SidebarAlerts alerts){
        if(rule.actionSound && !headless){
            Sound s = rule.soundCue.resolve();
            if(s != null) s.play();
        }
        if(alerts != null && rule.actionNotify){
            String baseName = rule.name == null || rule.name.trim().isEmpty() ? rule.triggerType.label : rule.name.trim();
            String detail = rule.conditionSummaryText();
            if(rule.actionSendChat && rule.chatMessage != null && !rule.chatMessage.trim().isEmpty()){
                String preview = rule.chatMessage.trim()
                    .replace("{name}", baseName)
                    .replace("{detail}", detail)
                    .replace("{player}", "Player")
                    .replace("{x}", "0")
                    .replace("{y}", "0");
                detail = "Chat: " + preview;
            }
            alerts.recordCustomEventAlert(
                "test." + (rule.id != null && !rule.id.isEmpty() ? rule.id : baseName),
                rule.notifySeverity,
                baseName + " (Test)",
                detail,
                rule.resolveSpriteIcon(),
                false,
                0f,
                0f,
                CombineMode.always,
                60f,
                null,
                rule.resolveNotifColor()
            );
        }
    }

    // ---- Action execution ----

    public void executeActions(
        WatcherRule rule,
        SidebarAlerts alerts,
        String title,
        String detail,
        @Nullable TextureRegion icon,
        boolean persistent,
        boolean hasLoc,
        float wx,
        float wy,
        @Nullable Player targetPlayer
    ){
        executeActions(rule, alerts, title, detail, icon, persistent, hasLoc, wx, wy, targetPlayer, null);
    }

    public void executeActions(
        WatcherRule rule,
        SidebarAlerts alerts,
        String title,
        String detail,
        @Nullable TextureRegion icon,
        boolean persistent,
        boolean hasLoc,
        float wx,
        float wy,
        @Nullable Player targetPlayer,
        @Nullable Seq<MetricChip> chips
    ){
        long now = Time.millis();
        rule.lastTriggeredMillis = now;
        rule.lastDetail = detail;
        rule.hasLastLocation = hasLoc;
        rule.lastWorldX = wx;
        rule.lastWorldY = wy;
        rule.fireCount++;

        if(rule.actionNotify && !rule.builtIn){
            if(persistent){
                alerts.upsertCustomStateAlert(rule.id, rule.notifySeverity, title, detail, icon, hasLoc, wx, wy, chips, false);
            }else{
                String sourceKey = (targetPlayer != null && targetPlayer.name != null)
                    ? ChatTranslator.stripFormatting(targetPlayer.name)
                    : null;
                alerts.recordCustomEventAlert(rule.id, rule.notifySeverity, title, detail, icon, hasLoc, wx, wy, rule.combineMode, rule.combineParam, sourceKey, rule.resolveNotifColor());
            }
        }

        if(rule.actionSound && !headless){
            Sound s = rule.soundCue.resolve();
            if(s != null) s.play();
        }

        if(rule.actionFlashTaskbar && !headless && platform != null && platform.isWindowInBackground()){
            platform.flashTaskbar();
        }

        if(rule.actionAutoPause && state != null && state.isGame() && (net == null || !net.client())){
            state.set(State.paused);
        }

        if(rule.actionSnapshot && (net == null || !net.client()) && control != null && control.snapshots != null && control.snapshots.canTakeSnapshot()){
            control.snapshots.takeSnapshot(true);
        }

        if(rule.actionAutoPan && hasLoc && control != null && control.input != null){
            control.input.panCamera(Tmp.v1.set(wx, wy));
        }

        if(rule.actionSendChat && rule.chatMessage != null && !rule.chatMessage.trim().isEmpty()
            && ui != null && ui.chatfrag != null
            && now - rule.lastChatSentMillis >= MIN_CHAT_ACTION_INTERVAL_MS){
            rule.lastChatSentMillis = now;
            String pName = targetPlayer != null && targetPlayer.name != null ? Strings.stripColors(targetPlayer.name) : "";
            String msg = rule.chatMessage.trim()
                .replace("{name}", rule.name)
                .replace("{detail}", detail)
                .replace("{player}", pName)
                .replace("{x}", hasLoc ? Integer.toString(World.toTile(wx)) : "?")
                .replace("{y}", hasLoc ? Integer.toString(World.toTile(wy)) : "?");
            if(rule.chatTeamOnly && net != null && net.active() && !msg.startsWith("/")){
                msg = "/t " + msg;
            }
            ui.chatfrag.submitExternalMessage(msg);
        }

        executeHostPlayerAction(rule, targetPlayer);

        if(rule.oneShot){
            rule.enabled = false;
            save();
        }
        version++;
    }

    /** Strictly host-only player moderation action (never targets local host player). */
    public static boolean executeHostPlayerAction(WatcherRule rule, @Nullable Player targetPlayer){
        if(rule.hostPlayerAction == HostPlayerAction.none) return false;
        if(net == null || !net.server() || net.client()) return false;
        if(targetPlayer == null || targetPlayer == player) return false;

        switch(rule.hostPlayerAction){
            case kick -> targetPlayer.kick("Watcher: " + (rule.name.isEmpty() ? rule.triggerType.label : rule.name), 0);
            case ban -> {
                if(netServer != null && netServer.admins != null && targetPlayer.uuid() != null){
                    netServer.admins.banPlayer(targetPlayer.uuid());
                }
                targetPlayer.kick(Packets.KickReason.banned);
            }
            case team0 -> targetPlayer.team(Team.derelict);
            default -> {
                return false;
            }
        }
        return true;
    }

    // ---- Periodic polling evaluator ----

    public void poll(float dt, SidebarAlerts alerts){
        ensureLoaded();
        if(state == null || !state.isGame() || player == null || dt <= 0f) return;

        boolean needCoreItems = false, needPower = false, needUnits = false, needReactors = false, needTurrets = false;
        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) || r.builtIn) continue;
            switch(r.triggerType){
                case coreItemAmount, coreItemRate -> needCoreItems = true;
                case powerBatteryPct, powerNetRate, powerSatisfactionPct -> needPower = true;
                case unitCount -> needUnits = true;
                case reactorDanger -> needReactors = true;
                case turretNoAmmo -> needTurrets = true;
                default -> {}
            }
        }

        CoreBlock.CoreBuild core = player.team() != null ? player.team().core() : null;
        if(needCoreItems && core != null && core.items != null && content != null){
            Seq<Item> all = content.items();
            for(int i = 0; i < all.size; i++){
                Item item = all.get(i);
                int cur = core.items.get(item);
                int prev = lastCoreItems.get(item.id, cur);
                float inst = (cur - prev) / dt;
                float smoothed = Mathf.lerp(coreItemRates.get(item.id, inst), inst, 0.35f);
                lastCoreItems.put(item.id, cur);
                coreItemRates.put(item.id, smoothed);
            }
        }else if(!needCoreItems && (!lastCoreItems.isEmpty() || !coreItemRates.isEmpty())){
            // Clear stale baselines while no core item rule is active to avoid fake spikes upon re-enabling
            lastCoreItems.clear();
            coreItemRates.clear();
        }

        PowerSnapshot pwr = (needPower && player.team() != null)
            ? sampleTeamPower(player.team())
            : PowerSnapshot.EMPTY;

        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) || r.builtIn) continue;
            switch(r.triggerType){
                case coreItemAmount -> evalCoreItemAmount(r, alerts, core);
                case coreItemRate -> evalCoreItemRate(r, alerts, core);
                case powerBatteryPct -> {
                    if(pwr.hasBattery()){
                        float pct = pwr.batteryPct();
                        evalThreshold(r, alerts, pct, Strings.autoFixed(pct, 0) + "%", null, false, 0f, 0f);
                    }else{
                        handleMissingTarget(r, alerts, "No battery");
                    }
                }
                case powerNetRate -> {
                    if(pwr.hasActiveGrid){
                        String prefix = pwr.netRatePerSec > 0.5f ? "+" : "";
                        evalThreshold(r, alerts, pwr.netRatePerSec, prefix + Strings.autoFixed(pwr.netRatePerSec, 0) + "/s", null, false, 0f, 0f);
                    }else{
                        handleMissingTarget(r, alerts, "No grid");
                    }
                }
                case powerSatisfactionPct -> {
                    if(pwr.hasActiveGrid){
                        evalThreshold(r, alerts, pwr.satisfactionPct, Strings.autoFixed(pwr.satisfactionPct, 0) + "%", null, false, 0f, 0f);
                    }else{
                        handleMissingTarget(r, alerts, "No grid");
                    }
                }
                case unitCount -> {
                    if(needUnits) evalUnitCount(r, alerts);
                }
                case waveReached -> evalWaveReached(r, alerts);
                case waveTimer -> evalWaveTimer(r, alerts);
                case reactorDanger -> {
                    if(needReactors) evalReactorDanger(r, alerts);
                }
                case turretNoAmmo -> {
                    if(needTurrets) evalTurretNoAmmo(r, alerts);
                }
                default -> {}
            }
        }
    }

    /** Aggregated active-grid power metrics for a team (ignores disconnected orphan nodes/consumers). */
    public record PowerSnapshot(boolean hasActiveGrid, float stored, float capacity, float netRatePerSec, float satisfactionPct){
        static final PowerSnapshot EMPTY = new PowerSnapshot(false, 0f, 0f, 0f, 0f);

        public boolean hasBattery(){
            return hasActiveGrid && capacity > 0.5f;
        }

        public float batteryPct(){
            return hasBattery() ? Mathf.clamp(stored / capacity * 100f, 0f, 100f) : 0f;
        }
    }

    public static PowerSnapshot sampleTeamPower(@Nullable Team team){
        if(team == null || Groups.powerGraph == null) return PowerSnapshot.EMPTY;
        float stored = 0f, cap = 0f, in = 0f, out = 0f;
        float weightedSatSum = 0f, demandWeightSum = 0f;
        boolean hasActive = false;
        IntSet seen = new IntSet();
        for(var pg : Groups.powerGraph){
            PowerGraph graph = pg.graph();
            if(graph == null || graph.all.isEmpty() || !seen.add(graph.getID())) continue;
            Building ref = graph.all.first();
            if(ref == null || ref.team != team) continue;
            if(graph.producers.isEmpty() && graph.batteries.isEmpty()) continue;

            hasActive = true;
            stored += graph.getLastPowerStored();
            cap += graph.getLastCapacity();
            float gIn = graph.getLastScaledPowerIn() * 60f;
            float gOut = graph.getLastScaledPowerOut() * 60f;
            in += gIn;
            out += gOut;
            if(gOut > 0.001f){
                weightedSatSum += Mathf.clamp(graph.getSatisfaction()) * gOut;
                demandWeightSum += gOut;
            }
        }
        if(!hasActive) return PowerSnapshot.EMPTY;
        float sat = demandWeightSum > 0.001f ? (weightedSatSum / demandWeightSum) : 1f;
        return new PowerSnapshot(true, stored, cap, in - out, Mathf.clamp(sat * 100f, 0f, 100f));
    }

    /** Single authoritative state-transition handler shared by every continuous/ALWAYS watcher evaluator. */
    private void applyStateTransition(
        WatcherRule r,
        SidebarAlerts alerts,
        boolean next,
        String title,
        String detail,
        @Nullable TextureRegion icon,
        boolean hasLoc,
        float wx,
        float wy,
        @Nullable Seq<MetricChip> chips
    ){
        if(r.isAlwaysTracker()){
            r.triggered = true;
            r.lastDetail = detail;
            alerts.upsertCustomStateAlert(r.id, r.notifySeverity, title, detail, icon, hasLoc, wx, wy, chips, true);
            return;
        }
        if(next && !r.triggered){
            r.triggered = true;
            executeActions(r, alerts, title, detail, icon, true, hasLoc, wx, wy, null, chips);
        }else if(next){
            r.lastDetail = detail;
            if(r.actionNotify){
                alerts.upsertCustomStateAlert(r.id, r.notifySeverity, title, detail, icon, hasLoc, wx, wy, chips, false);
            }
        }else if(r.triggered){
            r.triggered = false;
            r.lastDetail = "";
            alerts.removeCustomStateAlert(r.id);
            version++;
        }
    }

    private void handleMissingTarget(WatcherRule r, SidebarAlerts alerts, String fallbackDetail){
        String title = r.name.isEmpty() ? r.triggerType.label : r.name;
        applyStateTransition(r, alerts, false, title, fallbackDetail, null, false, 0f, 0f, null);
    }

    private void evalThreshold(WatcherRule r, SidebarAlerts alerts, float value, String detail, @Nullable TextureRegion icon, boolean hasLoc, float wx, float wy){
        evalThreshold(r, alerts, value, detail, icon, hasLoc, wx, wy, null, r.name.isEmpty() ? r.triggerType.label : r.name);
    }

    private void evalThreshold(
        WatcherRule r,
        SidebarAlerts alerts,
        float value,
        String detail,
        @Nullable TextureRegion icon,
        boolean hasLoc,
        float wx,
        float wy,
        @Nullable Seq<MetricChip> chips,
        String title
    ){
        boolean next = !r.isAlwaysTracker() && evaluateHysteresis(r.triggered, value, r.compareOp, r.triggerValue, r.reliefValue);
        applyStateTransition(r, alerts, next, title, detail, icon, hasLoc, wx, wy, chips);
    }

    private Seq<Item> getCachedItems(WatcherRule r){
        String key = r.targetName == null ? "" : r.targetName;
        if(!key.equals(r.cachedTargetKey) || r.cachedTargetItems == null){
            r.cachedTargetKey = key;
            r.cachedTargetItems = findItems(key);
            r.cachedTargetUnits = null;
            r.cachedTargetBlock = null;
            r.cachedTargetBlockResolved = false;
        }
        return r.cachedTargetItems;
    }

    private Seq<UnitType> getCachedUnitTypes(WatcherRule r){
        String key = r.targetName == null ? "" : r.targetName;
        if(!key.equals(r.cachedTargetKey) || r.cachedTargetUnits == null){
            r.cachedTargetKey = key;
            r.cachedTargetUnits = findUnitTypes(key);
            r.cachedTargetItems = null;
            r.cachedTargetBlock = null;
            r.cachedTargetBlockResolved = false;
        }
        return r.cachedTargetUnits;
    }

    private @Nullable Block getCachedBlock(WatcherRule r){
        String key = r.targetName == null ? "" : r.targetName;
        if(!key.equals(r.cachedTargetKey) || !r.cachedTargetBlockResolved){
            r.cachedTargetKey = key;
            r.cachedTargetBlock = key.isEmpty() ? null : findBlock(key);
            r.cachedTargetBlockResolved = true;
            r.cachedTargetItems = null;
            r.cachedTargetUnits = null;
        }
        return r.cachedTargetBlock;
    }

    private void evalCoreItemAmount(WatcherRule r, SidebarAlerts alerts, @Nullable CoreBlock.CoreBuild core){
        if(core == null || core.items == null || content == null){
            handleMissingTarget(r, alerts, "No core");
            return;
        }
        Seq<Item> selected = getCachedItems(r);
        if(selected.isEmpty()){
            handleMissingTarget(r, alerts, "No item");
            return;
        }
        float[] vals = new float[selected.size];
        Seq<MetricChip> chips = new Seq<>(selected.size);
        StringBuilder detailSb = new StringBuilder();
        for(int i = 0; i < selected.size; i++){
            Item item = selected.get(i);
            int amt = core.items.get(item);
            vals[i] = amt;
            boolean atCap = core.storageCapacity > 0 && amt >= core.storageCapacity;
            String num = amt >= 1000 ? UI.formatAmount(amt) : Integer.toString(amt);
            chips.add(new MetricChip(item.uiIcon, num, atCap));
            if(i > 0) detailSb.append(" \u00B7 ");
            detailSb.append(item.localizedName).append(": ").append(amt);
        }
        String title = (r.customName && r.name != null && !r.name.trim().isEmpty()) ? r.name.trim() : "";
        finishFloatArrayEval(r, alerts, vals, detailSb.toString(), selected.first().uiIcon, true, core.x, core.y, chips, title);
    }

    private void evalCoreItemRate(WatcherRule r, SidebarAlerts alerts, @Nullable CoreBlock.CoreBuild core){
        if(core == null || content == null){
            handleMissingTarget(r, alerts, "No core");
            return;
        }
        Seq<Item> selected = getCachedItems(r);
        if(selected.isEmpty()){
            handleMissingTarget(r, alerts, "No item");
            return;
        }
        float[] vals = new float[selected.size];
        Seq<MetricChip> chips = new Seq<>(selected.size);
        StringBuilder detailSb = new StringBuilder();
        for(int i = 0; i < selected.size; i++){
            Item item = selected.get(i);
            float rate = coreItemRates.get(item.id, 0f);
            vals[i] = rate;
            String txt = (rate > 0f ? "+" : "") + Strings.autoFixed(rate, 1) + "/s";
            chips.add(new MetricChip(item.uiIcon, txt, false));
            if(i > 0) detailSb.append(" \u00B7 ");
            detailSb.append(item.localizedName).append(": ").append(txt);
        }
        String title = (r.customName && r.name != null && !r.name.trim().isEmpty()) ? r.name.trim() : "";
        finishFloatArrayEval(r, alerts, vals, detailSb.toString(), selected.first().uiIcon, true, core.x, core.y, chips, title);
    }

    private void finishFloatArrayEval(
        WatcherRule r,
        SidebarAlerts alerts,
        float[] values,
        String detail,
        @Nullable TextureRegion icon,
        boolean hasLoc,
        float wx,
        float wy,
        Seq<MetricChip> chips,
        String title
    ){
        boolean next = !r.isAlwaysTracker() && evaluateAllFloatsHysteresis(r.triggered, values, r.compareOp, r.triggerValue, r.reliefValue);
        applyStateTransition(r, alerts, next, title, detail, icon, hasLoc, wx, wy, chips);
    }

    private void evalUnitCount(WatcherRule r, SidebarAlerts alerts){
        Seq<UnitType> selected = getCachedUnitTypes(r);
        Team myTeam = player.team();
        if(myTeam == null) return;
        String titlePrefix = (r.customName && r.name != null && !r.name.trim().isEmpty()) ? r.name.trim() : "";

        if(!selected.isEmpty()){
            int[] counts = new int[selected.size];
            float fx = 0f, fy = 0f;
            boolean hasLoc = false;
            if(!r.flagA){
                int cap = Units.getCap(myTeam);
                Teams.TeamData myData = myTeam.data();
                Seq<MetricChip> chips = new Seq<>(selected.size);
                StringBuilder detailSb = new StringBuilder();
                for(int i = 0; i < selected.size; i++){
                    UnitType ut = selected.get(i);
                    int c = myData.countType(ut);
                    counts[i] = c;
                    if(!hasLoc && c > 0){
                        Seq<Unit> cached = myData.unitCache(ut);
                        if(cached != null && !cached.isEmpty()){
                            Unit first = cached.first();
                            if(first != null && !first.dead()){
                                fx = first.x;
                                fy = first.y;
                                hasLoc = true;
                            }
                        }
                    }
                    boolean atCap = ut.useUnitCap && cap > 0 && c >= cap;
                    chips.add(new MetricChip(ut.uiIcon, Integer.toString(c), atCap));
                    if(i > 0) detailSb.append(" \u00B7 ");
                    detailSb.append(ut.localizedName).append(": ").append(c);
                }
                if(!hasLoc && Groups.unit != null){
                    for(Unit u : Groups.unit){
                        if(u == null || u.dead() || u.team != myTeam) continue;
                        if(selected.contains(u.type, true)){
                            fx = u.x;
                            fy = u.y;
                            hasLoc = true;
                            break;
                        }
                    }
                }
                finishUnitEval(r, alerts, counts, detailSb.toString(), selected.first().uiIcon, hasLoc, fx, fy, chips, titlePrefix);
            }else{
                if(state != null && state.teams != null){
                    for(Team t : Team.all){
                        if(t == myTeam || t == Team.derelict) continue;
                        Teams.TeamData td = state.teams.get(t);
                        if(td == null || td.unitCount <= 0) continue;
                        for(int i = 0; i < selected.size; i++){
                            UnitType ut = selected.get(i);
                            int c = td.countType(ut);
                            if(c > 0){
                                counts[i] += c;
                                if(!hasLoc){
                                    Seq<Unit> cached = td.unitCache(ut);
                                    if(cached != null && !cached.isEmpty()){
                                        Unit first = cached.first();
                                        if(first != null && !first.dead()){
                                            fx = first.x;
                                            fy = first.y;
                                            hasLoc = true;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if(!hasLoc && Groups.unit != null){
                    for(Unit u : Groups.unit){
                        if(u == null || u.dead() || u.team == myTeam || u.team == Team.derelict) continue;
                        if(selected.contains(u.type, true)){
                            fx = u.x;
                            fy = u.y;
                            hasLoc = true;
                            break;
                        }
                    }
                }
                Seq<MetricChip> chips = new Seq<>(selected.size);
                StringBuilder detailSb = new StringBuilder();
                for(int i = 0; i < selected.size; i++){
                    UnitType ut = selected.get(i);
                    int c = counts[i];
                    chips.add(new MetricChip(ut.uiIcon, Integer.toString(c), false));
                    if(i > 0) detailSb.append(" \u00B7 ");
                    detailSb.append(ut.localizedName).append(": ").append(c);
                }
                finishUnitEval(r, alerts, counts, detailSb.toString(), selected.first().uiIcon, hasLoc, fx, fy, chips, titlePrefix);
            }
            return;
        }

        int[] countsByType = unitEvaluator.countUnitsByType(myTeam, r.flagA);
        int count = unitEvaluator.totalCount(countsByType);
        int cap = r.flagA ? 0 : Units.getCap(myTeam);
        Seq<MetricChip> chips = unitEvaluator.buildAnyUnitChips(countsByType, content != null ? content.units() : null, cap, r.flagA);

        float fx = 0f, fy = 0f;
        boolean hasLoc = false;
        if(count > 0 && state != null && state.teams != null){
            if(!r.flagA){
                Seq<Unit> allyUnits = myTeam.data().units;
                if(allyUnits != null && !allyUnits.isEmpty()){
                    Unit u = allyUnits.first();
                    if(u != null && !u.dead()){
                        fx = u.x;
                        fy = u.y;
                        hasLoc = true;
                    }
                }
            }else{
                for(Team t : Team.all){
                    if(t == myTeam || t == Team.derelict) continue;
                    Teams.TeamData td = state.teams.get(t);
                    if(td != null && td.units != null && !td.units.isEmpty()){
                        Unit u = td.units.first();
                        if(u != null && !u.dead()){
                            fx = u.x;
                            fy = u.y;
                            hasLoc = true;
                            break;
                        }
                    }
                }
            }
        }
        if(!hasLoc && count > 0 && Groups.unit != null){
            for(Unit u : Groups.unit){
                if(u == null || u.dead()) continue;
                boolean matchTeam = r.flagA ? (u.team != myTeam && u.team != Team.derelict) : (u.team == myTeam);
                if(!matchTeam) continue;
                fx = u.x;
                fy = u.y;
                hasLoc = true;
                break;
            }
        }
        String fallbackTitle = titlePrefix.isEmpty() ? (r.flagA ? "Enemy" : "Ally") : titlePrefix;
        if(chips.isEmpty()){
            chips = Seq.with(new MetricChip(null, "0", false));
            evalThreshold(r, alerts, count, fallbackTitle + ": 0", null, hasLoc, fx, fy, chips, fallbackTitle);
        }else{
            evalThreshold(r, alerts, count, fallbackTitle + ": " + count, chips.first().icon, hasLoc, fx, fy, chips, titlePrefix);
        }
    }

    private void finishUnitEval(
        WatcherRule r,
        SidebarAlerts alerts,
        int[] counts,
        String detail,
        @Nullable TextureRegion icon,
        boolean hasLoc,
        float fx,
        float fy,
        Seq<MetricChip> chips,
        String title
    ){
        boolean next = !r.isAlwaysTracker() && evaluateAllUnitsHysteresis(r.triggered, counts, r.compareOp, r.triggerValue, r.reliefValue);
        applyStateTransition(r, alerts, next, title, detail, icon, hasLoc, fx, fy, chips);
    }

    private void evalWaveReached(WatcherRule r, SidebarAlerts alerts){
        int target = Math.max(1, Math.round(r.triggerValue));
        int wave = state.wave;
        if(r.lastCheckedWave < 0){
            // Seed baseline on first poll (new rule or save loaded mid-match) so we only fire on wave advances
            r.lastCheckedWave = wave;
            return;
        }
        if(wave == r.lastCheckedWave) return;
        boolean match = r.flagA
            ? (wave > r.lastCheckedWave && wave > 0 && wave % target == 0)
            : (wave >= target && r.lastCheckedWave < target);
        r.lastCheckedWave = wave;
        if(match){
            executeActions(r, alerts, r.name.isEmpty() ? "Wave " + wave : r.name, "Wave " + wave, null, false, false, 0f, 0f, null);
        }
    }

    private void evalWaveTimer(WatcherRule r, SidebarAlerts alerts){
        if(!state.rules.waves){
            handleMissingTarget(r, alerts, "No waves");
            return;
        }
        float sec = Math.max(0f, state.wavetime / 60f);
        String detail = ((int)Math.ceil(sec)) + "s";
        String title = r.name.isEmpty() ? (r.isAlwaysTracker() ? "Wave" : "Wave Incoming") : r.name;
        CompareOp op = r.compareOp != null ? r.compareOp : CompareOp.lte;
        boolean next = !r.isAlwaysTracker() && evaluateHysteresis(r.triggered, sec, op, r.triggerValue, r.reliefValue);
        applyStateTransition(r, alerts, next, title, detail, null, false, 0f, 0f, null);
    }

    private void evalReactorDanger(WatcherRule r, SidebarAlerts alerts){
        Team myTeam = player.team();
        if(myTeam == null) return;
        float cryoTrig = r.triggerValue > 0f ? r.triggerValue : 20f;
        float cryoRel = r.reliefValue > cryoTrig ? r.reliefValue : Math.min(100f, cryoTrig + 10f);
        float heatTrig = r.secondaryValue > 0f ? r.secondaryValue : 40f;
        float heatRel = (r.secondaryRelief >= 0f && r.secondaryRelief < heatTrig) ? r.secondaryRelief : Math.max(0f, heatTrig - 10f);

        boolean anyDanger = false;
        Building worst = null;
        float worstScore = -1f;
        String detail = "";

        Iterable<Building> reactors = indexer != null
            ? indexer.getFlagged(myTeam, mindustry.world.meta.BlockFlag.reactor)
            : myTeam.data().buildings;
        for(Building b : reactors){
            if(b instanceof NuclearReactor.NuclearReactorBuild rb && b.block instanceof NuclearReactor nr){
                // Ignore completely unfueled cold reactors (no thorium fuel & no heat -> cannot overheat/explode)
                boolean hasFuel = rb.items != null && rb.items.total() > 0;
                if(!hasFuel && rb.heat <= 0.01f) continue;

                float cryoPct = nr.liquidCapacity > 0f && rb.liquids != null ? (rb.liquids.currentAmount() / nr.liquidCapacity * 100f) : 100f;
                float heatPct = rb.heat * 100f;
                if(evaluateReactorDangerHysteresis(r.triggered, cryoPct, heatPct, cryoTrig, cryoRel, heatTrig, heatRel)){
                    anyDanger = true;
                    float score = Math.max(0f, cryoTrig - cryoPct) + Math.max(0f, heatPct - heatTrig) + heatPct * 0.01f;
                    if(worst == null || score > worstScore){
                        worst = b;
                        worstScore = score;
                        detail = "Cryo " + Math.round(cryoPct) + "% \u00B7 Heat " + Math.round(heatPct) + "%";
                    }
                }
            }
        }

        String title = r.name.isEmpty() ? "Reactor Danger" : r.name;
        boolean next = anyDanger && worst != null;
        applyStateTransition(r, alerts, next, title, detail, worst != null ? worst.block.uiIcon : null, worst != null,
            worst != null ? worst.x : 0f, worst != null ? worst.y : 0f, null);
    }

    private void evalTurretNoAmmo(WatcherRule r, SidebarAlerts alerts){
        Team myTeam = player.team();
        if(myTeam == null) return;
        Block filter = getCachedBlock(r);
        int dryCount = 0;
        Building first = null;
        Iterable<Building> candidates = filter != null
            ? myTeam.data().getBuildings(filter)
            : (indexer != null ? indexer.getFlagged(myTeam, mindustry.world.meta.BlockFlag.turret) : myTeam.data().buildings);
        for(Building b : candidates){
            if(b instanceof Turret.TurretBuild tb){
                if(filter != null && b.block != filter) continue;
                if(!tb.hasAmmo()){
                    if(first == null) first = b;
                    dryCount++;
                }
            }
        }
        float trig = Math.max(1f, r.triggerValue);
        boolean next = first != null && evaluateHysteresis(r.triggered, dryCount, CompareOp.gte, trig, Math.max(0f, r.reliefValue));
        String title = r.name.isEmpty() ? "Turret Dry" : r.name;
        applyStateTransition(r, alerts, next, title, dryCount + " without ammo",
            first != null ? first.block.uiIcon : null, first != null,
            first != null ? first.x : 0f, first != null ? first.y : 0f, null);
    }

    // ---- Event-driven evaluators (Chat + Multiplayer Player Behavior) ----

    public void onChatMessage(String rawMessage, SidebarAlerts alerts){
        ensureLoaded();
        ChatTranslator.ParsedMessage parsed = ChatTranslator.parseIncomingMessage(rawMessage);
        if(ChatTranslator.isOwnMessage(parsed)) return;
        String lowerBody = parsed.body.toLowerCase(Locale.ROOT);
        String myName = (player != null && player.name != null) ? ChatTranslator.stripFormatting(player.name).toLowerCase(Locale.ROOT) : "";

        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) || r.triggerType != TriggerType.chatKeyword) continue;
            String kw = r.targetName == null ? "" : r.targetName.trim().toLowerCase(Locale.ROOT);
            boolean matched = (!kw.isEmpty() && lowerBody.contains(kw))
                || (r.flagA && !myName.isEmpty() && lowerBody.contains(myName));
            if(matched){
                String title = r.name.isEmpty() ? "Chat Match" : r.name;
                String detail = parsed.sender.isEmpty() ? parsed.body : (parsed.sender + ": " + parsed.body);
                if(detail.length() > 48) detail = detail.substring(0, 48) + "...";
                executeActions(r, alerts, title, detail, null, false, false, 0f, 0f, null);
            }
        }
    }

    /** Evaluates allied block overwrites at build start, skipping strict exact-direction/config total upgrades. */
    public int evaluateOverwriteAtBegin(
        @Nullable Player actor,
        @Nullable Tile tile,
        @Nullable Block newBlock,
        int newRotation,
        @Nullable Seq<Building> prevBuilds,
        Team team,
        long simNowMs
    ){
        if(tile == null || player == null || team != player.team()) return 0;
        String actorName = actor != null && actor.name != null ? ChatTranslator.stripFormatting(actor.name) : "";
        return tamper.evaluateOverwriteAtBegin(actorName, tile.pos(), newBlock, newRotation, prevBuilds, team, simNowMs);
    }

    /** Verifies deferred configurable/linked upgrade candidates once construction finishes. */
    public void onPlayerPendingUpgradeResolved(SidebarAlerts alerts, @Nullable Player actor, Team team, @Nullable Tile tile, boolean breaking){
        if(tile == null || player == null || team != player.team()) return;
        TamperDetector.PendingUpgrade failed = tamper.resolvePendingUpgrade(tile.pos(), tile.build, breaking);
        if(failed == null || breaking) return;

        ensureLoaded();
        String actorName = !failed.actorKey.isEmpty()
            ? failed.actorKey
            : (actor != null && actor.name != null ? ChatTranslator.stripFormatting(actor.name) : "");
        if(actorName.isEmpty()) return;
        String myName = player.name != null ? ChatTranslator.stripFormatting(player.name) : "";
        if(actor == Vars.player || (!myName.isEmpty() && actorName.equals(myName))) return;

        long now = alerts != null ? alerts.clock.simNowMs() : Time.millis();
        float wx = tile.drawx(), wy = tile.drawy();

        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) || r.builtIn || r.triggerType != TriggerType.mpSuspiciousTamper || !r.flagA) continue;
            float winSec = Math.max(1f, r.secondaryValue > 0f ? r.secondaryValue : 10f);
            int need = Math.max(1, Math.round(r.triggerValue > 0f ? r.triggerValue : 5f));
            int count = tamper.recordOverwrite(actorName, 1, now, (long)(winSec * 1000f));
            if(count >= need){
                tamper.clearOverwriteWindow(actorName);
                executeActions(r, alerts, r.name.isEmpty() ? "Mass Overwrite" : r.name,
                    actorName + " overwrote " + count + " blocks",
                    failed.newBlock != null ? failed.newBlock.uiIcon : null, false, true, wx, wy, actor);
            }
        }
    }

    /** Records that {@code actor} placed a block on {@code tile} so self-configuring/rotating it within 30s is ignored. */
    public void onPlayerBlockPlaced(@Nullable Player actor, Team team, @Nullable Tile tile, long simNowMs){
        if(actor == null || tile == null || player == null) return;
        if(team != player.team()) return;
        String actorName = actor.name != null ? ChatTranslator.stripFormatting(actor.name) : "";
        if(!actorName.isEmpty()){
            tamper.recordPlayerBuild(actorName, tile.pos(), simNowMs);
        }
    }

    public void onPlayerBlockAction(SidebarAlerts alerts, @Nullable Player actor, Team team, @Nullable Tile tile, @Nullable Block placedBlock, int overwrittenAlliedCount, boolean breaking){
        ensureLoaded();
        if(tile == null || player == null) return;
        Team myTeam = player.team();
        if(team != myTeam) return;

        String actorName = actor != null && actor.name != null ? ChatTranslator.stripFormatting(actor.name) : "";
        boolean isOtherPlayer = actor != null && actor != Vars.player && !actorName.isEmpty();
        long now = alerts != null ? alerts.clock.simNowMs() : Time.millis();
        float wx = tile.drawx(), wy = tile.drawy();

        if(!breaking && !actorName.isEmpty()){
            tamper.recordPlayerBuild(actorName, tile.pos(), now);
        }

        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) || r.builtIn || !r.triggerType.isMultiplayerBehavior()) continue;
            switch(r.triggerType){
                case mpMassDeconstruct -> {
                    if(breaking && isOtherPlayer){
                        float winSec = Math.max(1f, r.secondaryValue > 0f ? r.secondaryValue : 10f);
                        int need = Math.max(1, Math.round(r.triggerValue > 0f ? r.triggerValue : 6f));
                        int count = tamper.recordDeconstruct(actorName, now, (long)(winSec * 1000f));
                        if(count >= need){
                            tamper.clearDeconstructWindow(actorName);
                            executeActions(r, alerts, r.name.isEmpty() ? "Mass Deconstruct" : r.name,
                                actorName + " broke " + count + " in " + Math.round(winSec) + "s",
                                null, false, true, wx, wy, actor);
                        }
                    }
                }
                case mpDangerousReactor -> {
                    if(!breaking && isOtherPlayer && placedBlock instanceof NuclearReactor){
                        float coreDistTiles = r.triggerValue > 0f ? r.triggerValue : 16f;
                        CoreBlock.CoreBuild core = myTeam.core();
                        boolean nearCore = core != null && Mathf.dst(wx, wy, core.x, core.y) <= coreDistTiles * tilesize;
                        boolean missingCryo = r.flagA && !hasCryoNearby(tile);
                        if(nearCore || missingCryo){
                            String reason = nearCore ? "near core" : "no cryo nearby";
                            executeActions(r, alerts, r.name.isEmpty() ? "Dangerous Reactor" : r.name,
                                actorName + " placed " + reason, placedBlock.uiIcon, false, true, wx, wy, actor);
                        }
                    }
                }
                case mpWatchedPlayer -> {
                    if(actor != null && !actorName.isEmpty()){
                        String filter = r.targetName == null ? "" : r.targetName.trim().toLowerCase(Locale.ROOT);
                        if(filter.isEmpty() || actorName.toLowerCase(Locale.ROOT).contains(filter)){
                            String verb = breaking ? "breaking" : (placedBlock != null ? "built " + placedBlock.localizedName : "action");
                            executeActions(r, alerts, r.name.isEmpty() ? actorName : r.name,
                                actorName + " " + verb, placedBlock != null ? placedBlock.uiIcon : null, false, true, wx, wy, actor);
                        }
                    }
                }
                case mpSuspiciousTamper -> {
                    if(!breaking && isOtherPlayer && r.flagA && overwrittenAlliedCount > 0){
                        float winSec = Math.max(1f, r.secondaryValue > 0f ? r.secondaryValue : 10f);
                        int need = Math.max(1, Math.round(r.triggerValue > 0f ? r.triggerValue : 5f));
                        int count = tamper.recordOverwrite(actorName, overwrittenAlliedCount, now, (long)(winSec * 1000f));
                        if(count >= need){
                            tamper.clearOverwriteWindow(actorName);
                            executeActions(r, alerts, r.name.isEmpty() ? "Mass Overwrite" : r.name,
                                actorName + " overwrote " + count + " blocks",
                                placedBlock != null ? placedBlock.uiIcon : null, false, true, wx, wy, actor);
                        }
                    }
                }
                default -> {}
            }
        }
    }

    public void onPlayerConfigAction(SidebarAlerts alerts, @Nullable Player actor, @Nullable Building build){
        ensureLoaded();
        if(actor == null || build == null || player == null) return;
        if(build.team != player.team()) return;
        String actorName = actor.name != null ? ChatTranslator.stripFormatting(actor.name) : "";
        if(actorName.isEmpty()) return;
        boolean isOtherPlayer = actor != Vars.player;
        long now = alerts != null ? alerts.clock.simNowMs() : Time.millis();

        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) || r.builtIn) continue;
            if(r.triggerType == TriggerType.mpWatchedPlayer){
                String filter = r.targetName == null ? "" : r.targetName.trim().toLowerCase(Locale.ROOT);
                if(filter.isEmpty() || actorName.toLowerCase(Locale.ROOT).contains(filter)){
                    executeActions(r, alerts, r.name.isEmpty() ? actorName : r.name,
                        actorName + " configured " + build.block.localizedName, build.block.uiIcon, false, true, build.x, build.y, actor);
                }
            }else if(r.triggerType == TriggerType.mpSuspiciousTamper && r.flagB && isOtherPlayer){
                float winSec = Math.max(1f, r.secondaryValue > 0f ? r.secondaryValue : 10f);
                int need = Math.max(1, Math.round(r.triggerValue > 0f ? r.triggerValue : 5f));
                int count = tamper.recordConfigEdit(actorName, build.block, build.pos(), now, (long)(winSec * 1000f));
                if(count >= need){
                    tamper.clearConfigWindow(actorName);
                    executeActions(r, alerts, r.name.isEmpty() ? "Config Tampering" : r.name,
                        actorName + " edited " + count + " blocks", build.block.uiIcon, false, true, build.x, build.y, actor);
                }
            }
        }
    }

    public void onPlayerRotateAction(SidebarAlerts alerts, @Nullable Player actor, @Nullable Building build){
        ensureLoaded();
        if(actor == null || build == null || player == null) return;
        if(build.team != player.team()) return;
        String actorName = actor.name != null ? ChatTranslator.stripFormatting(actor.name) : "";
        if(actorName.isEmpty()) return;
        boolean isOtherPlayer = actor != Vars.player;
        long now = alerts != null ? alerts.clock.simNowMs() : Time.millis();

        for(int i = 0; i < rules.size; i++){
            WatcherRule r = rules.get(i);
            if(!isRuleEffectivelyEnabled(r) || r.builtIn) continue;
            if(r.triggerType == TriggerType.mpWatchedPlayer){
                String filter = r.targetName == null ? "" : r.targetName.trim().toLowerCase(Locale.ROOT);
                if(filter.isEmpty() || actorName.toLowerCase(Locale.ROOT).contains(filter)){
                    executeActions(r, alerts, r.name.isEmpty() ? actorName : r.name,
                        actorName + " rotated " + build.block.localizedName, build.block.uiIcon, false, true, build.x, build.y, actor);
                }
            }else if(r.triggerType == TriggerType.mpSuspiciousTamper && r.flagB && isOtherPlayer){
                float winSec = Math.max(1f, r.secondaryValue > 0f ? r.secondaryValue : 10f);
                int need = Math.max(1, Math.round(r.triggerValue > 0f ? r.triggerValue : 5f));
                int count = tamper.recordRotateEdit(actorName, build.block, build.pos(), now, (long)(winSec * 1000f));
                if(count >= need){
                    tamper.clearConfigWindow(actorName);
                    executeActions(r, alerts, r.name.isEmpty() ? "Config Tampering" : r.name,
                        actorName + " tampered " + count + " blocks", build.block.uiIcon, false, true, build.x, build.y, actor);
                }
            }
        }
    }

    /** Returns true for any configurable block NOT on {@link TamperDetector}'s harmless ignored list. */
    public static boolean isSensitiveConfigBlock(@Nullable Block block){
        return !TamperDetector.isIgnoredConfigBlock(block);
    }

    public static int recordWindowEvent(ObjectMap<String, LongSeq> map, String key, long nowMs, long windowMs){
        LongSeq seq = map.get(key);
        if(seq == null){
            seq = new LongSeq(8);
            map.put(key, seq);
        }
        seq.add(nowMs);
        long cutoff = nowMs - windowMs;
        int write = 0;
        for(int i = 0; i < seq.size; i++){
            long t = seq.get(i);
            if(t >= cutoff){
                seq.set(write++, t);
            }
        }
        seq.size = write;
        return write;
    }

    private static boolean hasCryoNearby(Tile tile){
        if(world == null) return true;
        int rad = Math.round(CRYO_CHECK_RADIUS / tilesize);
        int tx = tile.x, ty = tile.y;
        for(int dx = -rad; dx <= rad; dx++){
            for(int dy = -rad; dy <= rad; dy++){
                Building b = world.build(tx + dx, ty + dy);
                if(b == null) continue;
                if(b.liquids != null && b.liquids.get(Liquids.cryofluid) > 0.1f) return true;
                if(b.block instanceof GenericCrafter gc && gc.outputLiquids != null){
                    for(var ls : gc.outputLiquids){
                        if(ls != null && ls.liquid == Liquids.cryofluid) return true;
                    }
                }
            }
        }
        return false;
    }

    public static Seq<Item> findItems(@Nullable String targetName){
        Seq<Item> out = new Seq<>();
        if(targetName == null || targetName.trim().isEmpty()) return out;
        String[] parts = targetName.split(",");
        for(String p : parts){
            Item it = findItem(p);
            if(it != null && !out.contains(it, true)){
                out.add(it);
            }
        }
        return out;
    }

    public static @Nullable Item findItem(@Nullable String name){
        if(content == null || name == null || name.trim().isEmpty()) return null;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for(Item i : content.items()){
            if(i.name.equalsIgnoreCase(lower) || (i.localizedName != null && i.localizedName.toLowerCase(Locale.ROOT).equals(lower))){
                return i;
            }
        }
        return null;
    }

    public static Seq<UnitType> findUnitTypes(@Nullable String targetName){
        Seq<UnitType> out = new Seq<>();
        if(targetName == null || targetName.trim().isEmpty()) return out;
        String[] parts = targetName.split(",");
        for(String p : parts){
            UnitType u = findUnitType(p);
            if(u != null && !out.contains(u, true)){
                out.add(u);
            }
        }
        return out;
    }

    public static @Nullable UnitType findUnitType(@Nullable String name){
        if(content == null || name == null || name.trim().isEmpty()) return null;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for(UnitType u : content.units()){
            if(u.name.equalsIgnoreCase(lower) || (u.localizedName != null && u.localizedName.toLowerCase(Locale.ROOT).equals(lower))){
                return u;
            }
        }
        return null;
    }

    public static @Nullable Block findBlock(@Nullable String name){
        if(content == null || name == null || name.trim().isEmpty()) return null;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for(Block b : content.blocks()){
            if(b.name.equalsIgnoreCase(lower) || (b.localizedName != null && b.localizedName.toLowerCase(Locale.ROOT).equals(lower))){
                return b;
            }
        }
        return null;
    }
}
