package mindustry.ui;

import arc.*;
import arc.graphics.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.world.blocks.storage.CoreBlock.*;

import static mindustry.Vars.*;

public class CoreItemsDisplay extends Table{
    private final ObjectSet<Item> usedItems = new ObjectSet<>();
    private final ObjectSet<Item> displayedItems = new ObjectSet<>();
    private final RateTracker rateTracker = new RateTracker();
    private CoreBuild core;
    private Team lastTeam;
    private @Nullable Planet lastPlanet;
    private float rateTimer = 0f;
    private float unlockCheckTimer = 0f;
    private boolean lastShowRates = ForkQoL.coreItemRates;
    private boolean lastShowZero = ForkQoL.coreItemShowZero;
    private int lastCols = ForkQoL.coreItemCols;
    private boolean needsRecheck = true;
    private int[] sampleBuf = {};

    public CoreItemsDisplay(){
        Events.on(UnlockEvent.class, e -> {
            if(e.content instanceof Item){
                needsRecheck = true;
            }
        });
        rebuild();
    }

    public static boolean shouldShowItem(
        @Nullable Item item,
        boolean showAllUnlocked,
        @Nullable Planet planet,
        @Nullable ObjectSet<Item> hiddenBuildItems,
        boolean unlockedNow,
        int currentAmount,
        boolean wasUsed
    ){
        if(item == null) return false;
        if(currentAmount > 0 || wasUsed) return true;
        if(!showAllUnlocked || !unlockedNow) return false;
        if(!item.isOnPlanet(planet)) return false;
        return hiddenBuildItems == null || !hiddenBuildItems.contains(item);
    }

    private boolean computeDisplayedItems(ObjectSet<Item> out){
        boolean changed = false;
        Planet planet = state != null ? state.getPlanet() : null;
        boolean showZero = ForkQoL.coreItemShowZero;
        int count = 0;

        for(Item item : content.items()){
            int amt = core == null ? 0 : core.items.get(item);
            boolean show = shouldShowItem(item, showZero, planet, null, item.unlockedNow(), amt, usedItems.contains(item));
            if(show){
                count++;
                if(out != null){
                    out.add(item);
                }else if(!displayedItems.contains(item)){
                    changed = true;
                }
            }
        }
        if(out == null && count != displayedItems.size){
            changed = true;
        }
        return changed;
    }

    public void resetUsed(){
        usedItems.clear();
        displayedItems.clear();
        rateTracker.reset();
        rateTimer = 0f;
        unlockCheckTimer = 0f;
        lastTeam = null;
        lastPlanet = null;
        needsRecheck = true;
        background(null);
    }

    void rebuild(){
        clear();
        core = (Vars.player != null && Vars.player.team() != null) ? Vars.player.team().core() : null;
        displayedItems.clear();
        computeDisplayedItems(displayedItems);

        if(displayedItems.size > 0){
            background(Styles.black6);
            margin(4);
        }else{
            background(null);
        }

        lastShowRates = ForkQoL.coreItemRates;
        lastShowZero = ForkQoL.coreItemShowZero;
        lastCols = ForkQoL.coreItemCols;
        lastPlanet = state != null ? state.getPlanet() : null;
        needsRecheck = false;

        update(() -> {
            core = (Vars.player != null && Vars.player.team() != null) ? Vars.player.team().core() : null;
            Planet curPlanet = state != null ? state.getPlanet() : null;

            if(lastShowRates != ForkQoL.coreItemRates
                || lastShowZero != ForkQoL.coreItemShowZero
                || lastCols != ForkQoL.coreItemCols
                || lastPlanet != curPlanet
                || needsRecheck){
                rebuild();
                return;
            }

            if(core != null && core.team != lastTeam){
                lastTeam = core.team;
                rateTracker.reset();
                rateTimer = 0f;
            }

            if(ForkQoL.coreItemRates && core != null && Core.graphics != null && !state.isPaused()){
                rateTimer += Core.graphics.getDeltaTime();
                if(rateTimer >= 1.0f){
                    float dt = rateTimer;
                    rateTimer = 0f;
                    var items = content.items();
                    if(sampleBuf.length < items.size){
                        sampleBuf = new int[items.size];
                    }
                    for(int idx = 0; idx < items.size; idx++){
                        sampleBuf[idx] = core.items.get(items.get(idx));
                    }
                    rateTracker.sample(sampleBuf, items.size, dt);
                }
            }

            if(content.items().contains(item -> core != null && core.items.get(item) > 0 && usedItems.add(item))){
                rebuild();
                return;
            }

            if(ForkQoL.coreItemShowZero && Core.graphics != null){
                unlockCheckTimer += Core.graphics.getDeltaTime();
                if(unlockCheckTimer >= 0.5f){
                    unlockCheckTimer = 0f;
                    if(computeDisplayedItems(null)){
                        rebuild();
                    }
                }
            }
        });

        int i = 0;
        boolean showRates = ForkQoL.coreItemRates;

        for(Item item : content.items()){
            if(displayedItems.contains(item)){
                Image iconImg = image(item.uiIcon).size(iconSmall).padRight(3).tooltip(t -> t.background(Styles.black6).margin(4f).add(item.localizedName).style(Styles.outlineLabel)).get();
                iconImg.update(() -> iconImg.color.a = (core != null && core.items.get(item) > 0) ? 1f : 0.42f);
                if(showRates){
                    table(cell -> {
                        cell.left();
                        int initAmt = core == null ? 0 : core.items.get(item);
                        Label amt = cell.add(formatCoreAmount(initAmt)).left().get();
                        final int[] lastAmt = {initAmt};
                        amt.update(() -> {
                            int current = core == null ? 0 : core.items.get(item);
                            if(current != lastAmt[0]){
                                lastAmt[0] = current;
                                amt.setText(formatCoreAmount(current));
                            }
                            boolean nearFull = core != null && core.block != null && core.storageCapacity > 0
                                && current >= core.storageCapacity * 0.9f;
                            amt.setColor(current == 0 ? Color.gray : (nearFull ? Pal.accent : Color.white));
                        });
                        cell.row();
                        float initRate = rateTracker.rate(item.id);
                        int initRounded = Math.round(initRate);
                        Label rateLbl = cell.add(formatRate(initRate), Styles.smallLabel).left().get();
                        final int[] lastRounded = {initRounded};
                        rateLbl.update(() -> {
                            int current = core == null ? 0 : core.items.get(item);
                            float r = rateTracker.rate(item.id);
                            int rounded = Math.round(r);
                            if(rounded != lastRounded[0]){
                                lastRounded[0] = rounded;
                                rateLbl.setText(formatRate(r));
                            }
                            rateLbl.setColor(r >= 0.5f ? Pal.heal : (r <= -0.5f ? Pal.remove : (current == 0 ? Color.gray : Color.lightGray)));
                        });
                    }).padRight(4).minWidth(60f).left().tooltip(t -> t.background(Styles.black6).margin(4f).label(() -> core == null ? "0" : core.items.get(item) + "").style(Styles.outlineLabel));
                }else{
                    int initAmt = core == null ? 0 : core.items.get(item);
                    Label amtLbl = add(formatCoreAmount(initAmt)).padRight(3).minWidth(58f).left().tooltip(t -> t.background(Styles.black6).margin(4f).label(() -> core == null ? "0" : core.items.get(item) + "").style(Styles.outlineLabel)).get();
                    final int[] lastAmt = {initAmt};
                    amtLbl.update(() -> {
                        int current = core == null ? 0 : core.items.get(item);
                        if(current != lastAmt[0]){
                            lastAmt[0] = current;
                            amtLbl.setText(formatCoreAmount(current));
                        }
                        amtLbl.setColor(current > 0 ? Color.white : Color.gray);
                    });
                }

                int cols = Math.max(1, ForkQoL.coreItemCols);
                if(++i % cols == 0){
                    row();
                }
            }
        }
    }

    /** Formats core item counts and rates with 3 significant digits for values >= 1,000. */
    public static String formatCoreAmount(long number){
        if(number == Long.MAX_VALUE) return "∞";
        if(number == Long.MIN_VALUE) return "-∞";

        long mag = Math.abs(number);
        if(mag < 1_000L){
            return Long.toString(number);
        }

        String sign = number < 0 ? "-" : "";
        String k = UI.thousands != null ? UI.thousands : "k";
        String m = UI.millions != null ? UI.millions : "m";
        String b = UI.billions != null ? UI.billions : "b";

        if(mag >= 999_500_000L){
            return sign + formatScaled3Sig(mag, 1_000_000_000L, b);
        }else if(mag >= 999_500L){
            return sign + formatScaled3Sig(mag, 1_000_000L, m);
        }else{
            return sign + formatScaled3Sig(mag, 1_000L, k);
        }
    }

    private static String formatScaled3Sig(long mag, long scale, String unit){
        if(mag < 10L * scale){
            long hundredths = (mag * 100L + scale / 2L) / scale;
            if(hundredths >= 1000L){
                return "10.0[gray]" + unit + "[]";
            }
            long whole = hundredths / 100L;
            long frac = hundredths % 100L;
            return whole + "." + (frac < 10 ? "0" : "") + frac + "[gray]" + unit + "[]";
        }else if(mag < 100L * scale){
            long tenths = (mag * 10L + scale / 2L) / scale;
            if(tenths >= 1000L){
                return "100[gray]" + unit + "[]";
            }
            long whole = tenths / 10L;
            long frac = tenths % 10L;
            return whole + "." + frac + "[gray]" + unit + "[]";
        }else{
            long whole = (mag + scale / 2L) / scale;
            return whole + "[gray]" + unit + "[]";
        }
    }

    private static String formatRate(float rate){
        int rounded = Math.round(rate);
        if(rounded == 0) return "";
        return (rounded > 0 ? "+" : "") + formatCoreAmount(rounded) + "/s";
    }

    /**
     * Exponential moving average tracker for core item net gain/loss rates.
     */
    public static final class RateTracker{
        private static final float ALPHA = 0.35f;
        private int[] lastCounts = {};
        private float[] ratesPerSec = {};
        private boolean initialized = false;

        public void sample(int[] counts, float deltaSec){
            sample(counts, counts == null ? 0 : counts.length, deltaSec);
        }

        public void sample(int[] counts, int length, float deltaSec){
            if(counts == null || length <= 0 || deltaSec <= 0.001f) return;
            if(lastCounts.length < length){
                lastCounts = java.util.Arrays.copyOf(lastCounts, length);
                ratesPerSec = java.util.Arrays.copyOf(ratesPerSec, length);
                initialized = false;
            }
            if(!initialized){
                System.arraycopy(counts, 0, lastCounts, 0, length);
                java.util.Arrays.fill(ratesPerSec, 0f);
                initialized = true;
                return;
            }
            for(int i = 0; i < length; i++){
                float instant = (counts[i] - lastCounts[i]) / deltaSec;
                ratesPerSec[i] += ALPHA * (instant - ratesPerSec[i]);
                lastCounts[i] = counts[i];
            }
        }

        public float rate(int index){
            return (index >= 0 && index < ratesPerSec.length) ? ratesPerSec[index] : 0f;
        }

        public void reset(){
            initialized = false;
            java.util.Arrays.fill(ratesPerSec, 0f);
            java.util.Arrays.fill(lastCounts, 0);
        }
    }
}
