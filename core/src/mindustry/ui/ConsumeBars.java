package mindustry.ui;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.style.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import arc.util.pooling.*;
import java.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.ctype.*;
import mindustry.entities.abilities.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.consumers.*;
import mindustry.world.meta.*;
import mindustry.world.modules.*;

/**
 * Renders 2-column grids of slim {@link Bar} progress meters for building item and payload consumers.
 */
public final class ConsumeBars{

    private ConsumeBars(){
    }

    public static String formatCompact(int amount){
        long val = amount;
        boolean neg = val < 0;
        long mag = neg ? -val : val;
        String sign = neg ? "-" : "";

        if(mag >= 1_000_000L){
            return sign + Strings.fixed(mag / 1_000_000f, 1) + "M";
        }
        if(mag >= 10_000L){
            return sign + (mag / 1000L) + "k";
        }
        if(mag >= 1000L){
            if(mag % 1000L == 0L){
                return sign + (mag / 1000L) + "k";
            }
            return sign + Strings.fixed(mag / 1000f, 1) + "k";
        }
        return sign + mag;
    }

    public static String formatFraction(int current, int required){
        String reqStr = formatCompact(Math.max(0, required));
        if(current <= 0){
            return "[#ff6b6b]0[]/" + reqStr;
        }
        return formatCompact(current) + "/" + reqStr;
    }

    public static float fraction(int current, int required){
        if(required <= 0){
            return current > 0 ? 1f : 0f;
        }
        return Mathf.clamp((float)current / (float)required);
    }

    public static Color barColor(Color source){
        Color out = (source == null || source.a <= 0.01f) ? new Color(Pal.accent) : new Color(source);
        if(out.value() < 0.45f){
            out.value(0.45f);
        }
        out.a = 1f;
        return out;
    }

    public static Color payloadColor(UnlockableContent content){
        if(content instanceof Block b && b.mapColor != null && b.mapColor.a > 0.01f){
            return barColor(b.mapColor);
        }
        return new Color(Pal.accent);
    }

    /** Formats a liquid volume or rate compactly (e.g., {@code 0}, {@code 8.5}, {@code 420}, {@code 1.8k}). */
    public static String formatLiquidVolume(float value){
        if(Float.isNaN(value) || value < 0.05f){
            return "0";
        }
        if(value >= 1_000_000f){
            return Strings.autoFixed(value / 1_000_000f, 1) + "m";
        }
        if(value >= 1000f){
            return Strings.autoFixed(value / 1000f, 1) + "k";
        }
        if(value >= 100f){
            return Integer.toString(Math.round(value));
        }
        return Strings.autoFixed(value, 1);
    }

    /** Formats a per-second liquid flux rate, returning an empty string while flow sampling is unavailable. */
    public static String formatLiquidFlux(float flux){
        if(Float.isNaN(flux) || flux < 0f){
            return "";
        }
        return formatLiquidVolume(flux) + "/s";
    }

    /** Formats a liquid bar label with current/max volume and optional per-second flux rate. */
    public static String formatLiquidBarText(String name, float current, float max, float flux){
        String baseName = name == null ? "" : name;
        String volumePart = formatLiquidVolume(current) + "/" + formatLiquidVolume(max);
        String fluxPart = formatLiquidFlux(flux);
        if(fluxPart.isEmpty()){
            return baseName.isEmpty() ? volumePart : baseName + " " + volumePart;
        }
        return (baseName.isEmpty() ? volumePart : baseName + " " + volumePart) + " [gray]|[] " + fluxPart;
    }

    /** Returns the supported liquids for {@code block}: filtered liquids from {@code block.liquidFilter} if any are set, otherwise all unlocked non-hidden liquids (falling back to all non-hidden liquids). */
    public static Seq<Liquid> supportedLiquids(Block block){
        Seq<Liquid> all = Vars.content == null ? new Seq<>() : Vars.content.liquids();
        Seq<Liquid> filtered = new Seq<>();
        if(block != null && block.liquidFilter != null){
            for(int i = 0; i < all.size; i++){
                Liquid l = all.get(i);
                if(!l.isHidden() && l.id < block.liquidFilter.length && block.liquidFilter[l.id]){
                    filtered.add(l);
                }
            }
        }
        if(filtered.isEmpty()){
            for(int i = 0; i < all.size; i++){
                Liquid l = all.get(i);
                if(!l.isHidden() && l.unlockedNow()){
                    filtered.add(l);
                }
            }
        }
        if(filtered.isEmpty()){
            for(int i = 0; i < all.size; i++){
                Liquid l = all.get(i);
                if(!l.isHidden()){
                    filtered.add(l);
                }
            }
        }
        return filtered;
    }

    /** Selects the active liquid from {@code liquids} at {@code timeSeconds} (1 second per sprite). */
    public static @Nullable Liquid cycleLiquid(Seq<Liquid> liquids, float timeSeconds){
        if(liquids == null || liquids.isEmpty()) return null;
        int idx = Math.floorMod((int)Math.floor(timeSeconds), liquids.size);
        return liquids.get(idx);
    }

    /** Creates a {@link Bar} that displays liquid sprite (or name when disabled), current/max volume, and flux rate when enabled. */
    public static Bar createLiquidBar(Prov<String> nameProv, @Nullable Prov<TextureRegion> iconProv, Prov<Color> colorProv, Floatp amountProv, float maxCapacity, Floatp fluxProv){
        Prov<CharSequence> textProv = new Prov<>(){
            boolean lastDetails;
            boolean lastHasIcon;
            String lastName;
            int lastCurBucket = Integer.MIN_VALUE;
            int lastFluxBucket = Integer.MIN_VALUE;
            String cachedText = "";

            @Override
            public CharSequence get(){
                boolean details = ForkQoL.liquidBarDetails;
                String name = nameProv.get();
                if(!details){
                    if(details != lastDetails || !Objects.equals(name, lastName)){
                        lastDetails = false;
                        lastHasIcon = false;
                        lastName = name;
                        lastCurBucket = Integer.MIN_VALUE;
                        lastFluxBucket = Integer.MIN_VALUE;
                        cachedText = name == null ? "" : name;
                    }
                    return cachedText;
                }

                boolean hasIcon = iconProv != null && iconProv.get() != null;
                float cur = amountProv.get();
                float flux = fluxProv.get();
                int curBucket = Float.isNaN(cur) ? 0 : Math.round(Math.max(0f, cur) * 10f);
                int fluxBucket = Float.isNaN(flux) || flux < 0f ? -1 : Math.round(flux * 10f);
                if(details != lastDetails || hasIcon != lastHasIcon || curBucket != lastCurBucket || fluxBucket != lastFluxBucket || (!hasIcon && !Objects.equals(name, lastName))){
                    lastDetails = true;
                    lastHasIcon = hasIcon;
                    lastName = name;
                    lastCurBucket = curBucket;
                    lastFluxBucket = fluxBucket;
                    cachedText = formatLiquidBarText(hasIcon ? "" : name, cur, maxCapacity, flux);
                }
                return cachedText;
            }
        };

        return new Bar(textProv, colorProv, () -> maxCapacity <= 0f ? 0f : amountProv.get() / maxCapacity)
            .icon(() -> ForkQoL.liquidBarDetails && iconProv != null ? iconProv.get() : null);
    }

    /** Returns true when a liquid consumer's bottom icon is redundant because sprite-backed liquid bars already show it. */
    public static boolean shouldHideLiquidConsumptionIcon(Block block, Consume cons){
        return ForkQoL.liquidBarDetails && block != null && block.hasLiquids && (
            cons instanceof ConsumeLiquidBase ||
            cons instanceof ConsumeLiquids ||
            cons instanceof ConsumeLiquidsDynamic
        );
    }

    /** Formats an HP value as an exact integer below 100k (ceil for fractional positive HP) or compact k/m above. */
    public static String formatHealthValue(float value){
        if(Float.isNaN(value) || value <= 0f) return "0";
        long rounded = (long)Math.ceil(value);
        if(rounded >= 1_000_000L){
            return Strings.autoFixed(rounded / 1_000_000f, 1) + "m";
        }
        if(rounded >= 100_000L){
            return Strings.autoFixed(rounded / 1000f, 1) + "k";
        }
        return Long.toString(rounded);
    }

    /** Formats a building health bar label with current/max HP. */
    public static String formatHealthBarText(String label, float current, float max){
        String base = label == null ? "" : label;
        String hp = formatHealthValue(current) + "/" + formatHealthValue(max);
        return base.isEmpty() ? hp : base + ": " + hp;
    }

    /** Creates the building health {@link Bar} showing current/max HP when enabled (with per-bar text caching). */
    public static Bar createHealthBar(Building entity){
        return createCachedHealthBar(() -> entity.health, () -> entity.maxHealth, entity::healthf);
    }

    /** Creates the unit health {@link Bar} showing current/max HP when enabled (with per-bar text caching). */
    public static Bar createHealthBar(Unit unit){
        return createCachedHealthBar(() -> unit.health, () -> unit.maxHealth, unit::healthf);
    }

    /** Formats a shield bar label with current shield amount. */
    public static String formatShieldBarText(String label, float current){
        String base = label == null ? "" : label;
        String val = formatHealthValue(current);
        return base.isEmpty() ? val : base + ": " + val;
    }

    public static boolean hasForceFieldAbility(@Nullable Unit unit){
        if(unit == null || unit.abilities == null) return false;
        for(Ability ability : unit.abilities){
            if(ability instanceof ForceFieldAbility){
                return true;
            }
        }
        return false;
    }

    public static boolean shouldShowUnitShieldBar(@Nullable Unit unit){
        return unit != null && unit.shield > 0.1f && !hasForceFieldAbility(unit);
    }

    /** Formats a unit status effect duration (ticks) as {@code Inf}, {@code M:SS}, or empty when inactive. */
    public static String formatUnitStatusDuration(@Nullable StatusEffect effect, float durationTicks){
        if((effect != null && effect.permanent) || Float.isInfinite(durationTicks) || durationTicks >= 360000f){
            return "Inf";
        }
        if(Float.isNaN(durationTicks) || durationTicks <= 0f){
            return "";
        }
        return UI.formatTime(durationTicks);
    }

    /** Populates {@code out} with active visible status effects on {@code unit}. */
    public static void collectVisibleUnitStatuses(@Nullable Unit unit, Seq<StatusEffect> out){
        out.clear();
        if(unit == null || Vars.content == null) return;
        Bits applied = unit.statusBits();
        if(applied == null || applied.isEmpty()) return;

        Seq<StatusEffect> all = Vars.content.statusEffects();
        for(int i = 0; i < all.size; i++){
            StatusEffect effect = all.get(i);
            if(applied.get(effect.id) && effect != StatusEffects.none && effect.show){
                out.add(effect);
            }
        }
    }

    /** Creates a {@link Bar} for a unit's generic shield ({@code Shield: <amount>}), 100% filled while active. */
    public static Bar createUnitShieldBar(Unit unit){
        Prov<CharSequence> textProv = new Prov<>(){
            long lastCur = Long.MIN_VALUE;
            String cachedText = "";

            @Override
            public CharSequence get(){
                float cur = unit.shield;
                long curKey = Float.isNaN(cur) || cur <= 0f ? 0L : (long)Math.ceil(cur);
                if(curKey != lastCur || cachedText.isEmpty()){
                    lastCur = curKey;
                    String label = Core.bundle != null ? Core.bundle.get("bar.shield", "Shield") : "Shield";
                    cachedText = formatShieldBarText(label, cur);
                }
                return cachedText;
            }
        };
        return new Bar(textProv, () -> Pal.accent, () -> unit.shield > 0.1f ? 1f : 0f).blink(Color.white);
    }

    /** Creates a cached ability shield {@link Bar} showing {@code Shield: cur/max} when HP numbers are enabled. */
    public static Bar createAbilityShieldBar(Floatp curProv, Floatp maxProv){
        Prov<CharSequence> textProv = new Prov<>(){
            boolean lastEnabled;
            long lastCur = Long.MIN_VALUE;
            long lastMax = Long.MIN_VALUE;
            String cachedText = "";

            @Override
            public CharSequence get(){
                boolean enabled = ForkQoL.buildingHealthBarNumbers;
                if(!enabled){
                    if(enabled != lastEnabled || cachedText.isEmpty()){
                        lastEnabled = false;
                        lastCur = Long.MIN_VALUE;
                        lastMax = Long.MIN_VALUE;
                        cachedText = Core.bundle != null ? Core.bundle.get("stat.shieldhealth", "Shield Health") : "Shield Health";
                    }
                    return cachedText;
                }
                float cur = curProv.get();
                float max = maxProv.get();
                long curKey = Float.isNaN(cur) || cur <= 0f ? 0L : (long)Math.ceil(cur);
                long maxKey = Float.isNaN(max) || max <= 0f ? 0L : (long)Math.ceil(max);
                if(enabled != lastEnabled || curKey != lastCur || maxKey != lastMax){
                    lastEnabled = true;
                    lastCur = curKey;
                    lastMax = maxKey;
                    String label = Core.bundle != null ? Core.bundle.get("bar.shield", "Shield") : "Shield";
                    cachedText = formatHealthBarText(label, cur, max);
                }
                return cachedText;
            }
        };
        return new Bar(textProv, () -> Pal.accent, () -> {
            float m = maxProv.get();
            return m <= 0f ? 0f : Mathf.clamp(curProv.get() / m);
        }).blink(Color.white);
    }

    private static Bar createCachedHealthBar(Floatp curProv, Floatp maxProv, Floatp fracProv){
        Prov<CharSequence> textProv = new Prov<>(){
            boolean lastEnabled;
            long lastCur = Long.MIN_VALUE;
            long lastMax = Long.MIN_VALUE;
            String cachedText = "";

            @Override
            public CharSequence get(){
                String label = Core.bundle != null ? Core.bundle.get("stat.health", "Health") : "Health";
                boolean enabled = ForkQoL.buildingHealthBarNumbers;
                if(!enabled){
                    if(enabled != lastEnabled || cachedText.isEmpty()){
                        lastEnabled = false;
                        lastCur = Long.MIN_VALUE;
                        lastMax = Long.MIN_VALUE;
                        cachedText = label;
                    }
                    return cachedText;
                }
                float cur = curProv.get();
                float max = maxProv.get();
                long curKey = Float.isNaN(cur) || cur <= 0f ? 0L : (long)Math.ceil(cur);
                long maxKey = Float.isNaN(max) || max <= 0f ? 0L : (long)Math.ceil(max);
                if(enabled != lastEnabled || curKey != lastCur || maxKey != lastMax){
                    lastEnabled = true;
                    lastCur = curKey;
                    lastMax = maxKey;
                    cachedText = formatHealthBarText(label, cur, max);
                }
                return cachedText;
            }
        };
        return new Bar(textProv, () -> Pal.health, fracProv).blink(Color.white);
    }

    /** Returns gold ({@link Pal#accent}) when at full capacity, otherwise white. */
    public static Color unitItemCountColor(int amount, int capacity){
        return (capacity > 0 && amount >= capacity) ? Pal.accent : Color.white;
    }

    /** Formats a unit hover panel item bar label: {@code cur/cap} when carrying an item, or {@code Items: 0/cap} when empty. */
    public static String formatUnitItemBarText(@Nullable Item item, int amount, int capacity){
        int safeAmt = Math.max(0, amount);
        int safeCap = Math.max(0, capacity);
        if(item != null && safeAmt > 0){
            return formatFraction(safeAmt, safeCap);
        }
        String frac = "0/" + formatCompact(safeCap);
        return Core.bundle != null ? Core.bundle.format("bar.items", frac) : "Items: " + frac;
    }

    /** Creates a cached {@link Bar} for a unit's carried item stack ({@code [sprite] cur/cap} when carrying, {@code Items: 0/cap} when empty). */
    public static Bar createUnitItemBar(Unit unit){
        Prov<CharSequence> textProv = new Prov<>(){
            Item lastItem;
            int lastAmt = Integer.MIN_VALUE;
            int lastCap = Integer.MIN_VALUE;
            String cachedText = "";

            @Override
            public CharSequence get(){
                Item item = unit.hasItem() ? unit.stack.item : null;
                int amt = item != null ? unit.stack.amount : 0;
                int cap = unit.itemCapacity();
                if(item != lastItem || amt != lastAmt || cap != lastCap){
                    lastItem = item;
                    lastAmt = amt;
                    lastCap = cap;
                    cachedText = formatUnitItemBarText(item, amt, cap);
                }
                return cachedText;
            }
        };

        Prov<Color> colorProv = new Prov<>(){
            Item lastItem;
            final Color cachedColor = new Color(Pal.items);

            @Override
            public Color get(){
                Item item = unit.hasItem() ? unit.stack.item : null;
                if(item != lastItem){
                    lastItem = item;
                    if(item == null){
                        cachedColor.set(Pal.items);
                    }else{
                        cachedColor.set(barColor(item.color));
                    }
                }
                return cachedColor;
            }
        };

        return new Bar(textProv, colorProv, () -> unit.hasItem() ? fraction(unit.stack.amount, unit.itemCapacity()) : 0f)
            .icon(() -> unit.hasItem() && unit.stack.item != null ? unit.stack.item.uiIcon : null);
    }

    /** Formats grid power net in / net out as a percentage string (e.g. {@code 0%}, {@code 50%}, {@code 150%}, {@code >999%}, or {@code --} when demand is zero with positive supply). */
    public static String formatPowerNetLoadPercent(float powerIn, float powerOut){
        float safeIn = Float.isNaN(powerIn) ? 0f : Math.max(0f, powerIn);
        float safeOut = Float.isNaN(powerOut) ? 0f : Math.max(0f, powerOut);
        if(safeOut <= 0.0001f){
            return safeIn <= 0.0001f ? "0%" : "--";
        }
        float pct = safeIn / safeOut * 100f;
        if(pct > 999f){
            return ">999%";
        }
        return Math.round(pct) + "%";
    }

    /** Appends the net in/out percentage to an existing power balance bar label. */
    public static String formatPowerBalanceText(String baseText, float powerIn, float powerOut){
        String base = baseText == null ? "" : baseText;
        String pct = formatPowerNetLoadPercent(powerIn, powerOut);
        return base.isEmpty() ? pct : base + " [gray]|[] " + pct;
    }

    public static void buildItems(Table parent, Building build, ItemStack[] stacks, Floatf<Building> multiplier){
        if(stacks == null || stacks.length == 0) return;
        int cols = stacks.length == 1 ? 1 : 2;
        float minWidth = cols == 1 ? 160f : 112f;

        parent.table(grid -> {
            for(int i = 0; i < stacks.length; i++){
                ItemStack stack = stacks[i];
                addBarCell(
                    grid,
                    stack.item.uiIcon,
                    barColor(stack.item.color),
                    () -> build.items == null ? 0 : build.items.get(stack.item),
                    () -> Math.round(stack.amount * multiplier.get(build)),
                    minWidth
                );
                if((i + 1) % cols == 0 && i + 1 < stacks.length){
                    grid.row();
                }
            }
            if(cols == 2 && stacks.length % 2 == 1){
                grid.add().growX().uniformX().minWidth(minWidth).pad(2f);
            }
        }).growX().padTop(2f).padBottom(2f);
    }

    public static void buildPayloads(Table parent, Building build, Seq<PayloadStack> stacks, Floatf<Building> multiplier){
        if(stacks == null || stacks.isEmpty()) return;
        int cols = stacks.size == 1 ? 1 : 2;
        float minWidth = cols == 1 ? 160f : 112f;

        parent.table(grid -> {
            for(int i = 0; i < stacks.size; i++){
                PayloadStack stack = stacks.get(i);
                addBarCell(
                    grid,
                    stack.item.uiIcon,
                    payloadColor(stack.item),
                    () -> build.getPayloads() == null ? 0 : build.getPayloads().get(stack.item),
                    () -> Math.round(stack.amount * multiplier.get(build)),
                    minWidth
                );
                if((i + 1) % cols == 0 && i + 1 < stacks.size){
                    grid.row();
                }
            }
            if(cols == 2 && stacks.size % 2 == 1){
                grid.add().growX().uniformX().minWidth(minWidth).pad(2f);
            }
        }).growX().padTop(2f).padBottom(2f);
    }

    private static void addBarCell(
        Table grid,
        TextureRegion icon,
        Color fillColor,
        Intp currentProv,
        Intp requiredProv,
        float minWidth
    ){
        int[] last = {-1, -1};
        String[] cachedText = {""};

        Bar bar = new Bar(
            () -> {
                int cur = currentProv.get();
                int req = Math.max(0, requiredProv.get());
                if(cur != last[0] || req != last[1]){
                    last[0] = cur;
                    last[1] = req;
                    cachedText[0] = formatFraction(cur, req);
                }
                return cachedText[0];
            },
            () -> fillColor,
            () -> fraction(currentProv.get(), requiredProv.get())
        );

        grid.table(cell -> {
            cell.left();
            cell.image(icon).scaling(Scaling.fit).size(18f).padRight(3f);
            cell.add(bar).height(18f).growX();
        }).growX().uniformX().minWidth(minWidth).pad(2f);
    }

    /** @return effective max item flux rate (items/sec, scaled by {@link Building#timeScale}), or 0 if uncapped/unknown. */
    public static float maxItemFluxRate(@Nullable Building build){
        if(build == null || build.block == null) return 0f;
        Block b = build.block;
        float base;
        if(b instanceof Conveyor c){
            base = c.displayedSpeed > 0f ? c.displayedSpeed : c.speed * 137.5f;
        }else if(b instanceof StackConveyor sc){
            base = sc.itemCapacity * sc.speed * 60f;
        }else if(b instanceof Duct d){
            base = d.speed > 0f ? 60f / d.speed : 0f;
        }else if(b instanceof DuctBridge db){
            base = db.speed > 0f ? 60f / db.speed : 0f;
        }else if(b instanceof DuctRouter dr){
            base = dr.speed > 0f ? 60f / dr.speed * Math.max(1, dr.itemCapacity) : 0f;
        }else if(b instanceof DuctJunction dj){
            base = dj.speed > 0f ? 60f / dj.speed : 0f;
        }else if(b instanceof OverflowDuct od){
            base = od.speed > 0f ? 60f / od.speed : 0f;
        }else if(b instanceof DirectionalUnloader du){
            base = du.speed > 0f ? 60f / du.speed : 0f;
        }else if(b instanceof Unloader u){
            base = u.speed > 0f ? 60f / u.speed : 0f;
        }else if(b instanceof BufferedItemBridge bib){
            base = bib.displayedSpeed;
        }else if(b instanceof ItemBridge ib){
            base = ib.transportTime > 0f ? 60f / ib.transportTime : 0f;
        }else if(b instanceof Junction j){
            base = j.displayedSpeed;
        }else{
            base = 0f;
        }
        return base * Math.max(0f, build.timeScale());
    }

    public static String formatTotalFluxBarText(float totalRate, float maxRate, String perSecUnit){
        if(totalRate < 0f) return "...";
        String unit = perSecUnit == null ? "" : perSecUnit;
        if(maxRate > 0f){
            return Strings.fixed(totalRate, 1) + "/" + Strings.fixed(maxRate, 1) + unit;
        }
        return Strings.fixed(totalRate, 1) + unit;
    }

    public static String formatItemFluxPercent(float itemRate, float totalRate){
        if(itemRate < 0f || totalRate < 0f) return "...";
        if(totalRate <= 0.0001f) return "0.0%";
        float pct = Mathf.clamp(100f * itemRate / totalRate, 0f, 100f);
        return Strings.fixed(pct, 1) + "%";
    }

    public static Element createItemFluxBar(Building build, ItemModule flowItems){
        return new SegmentedItemFluxBar(build, flowItems);
    }

    private static class SegmentedItemFluxBar extends Element{
        private static final Rect scissor = new Rect();
        private final Building build;
        private final ItemModule flowItems;
        private final String perSecUnit;
        private float value;

        SegmentedItemFluxBar(Building build, ItemModule flowItems){
            this.build = build;
            this.flowItems = flowItems;
            this.perSecUnit = " " + StatUnit.perSecond.localized();
        }

        @Override
        public void draw(){
            float totalRate = flowItems.getTotalFlowRate();
            float maxFlux = maxItemFluxRate(build);
            float targetFrac = totalRate <= 0f ? 0f : (maxFlux > 0f ? Mathf.clamp(totalRate / maxFlux, 0f, 1f) : 1f);
            value = Mathf.lerpDelta(value, targetFrac, 0.15f);
            if(Float.isNaN(value)) value = 0f;

            Drawable bar = Tex.bar;
            Draw.colorl(0.1f);
            Draw.alpha(parentAlpha);
            bar.draw(x, y, width, height);

            float filledWidth = width * Mathf.clamp(value, 0f, 1f);
            if(filledWidth > 0.5f && totalRate > 0f){
                Drawable top = Tex.barTop;
                float minBarTopW = Core.atlas.find("bar-top").width;
                float drawTopW = Math.max(filledWidth, minBarTopW);
                Seq<Item> order = flowItems.flowOrder();
                float segStart = 0f;
                boolean drewSlice = false;

                for(int i = 0; i < order.size; i++){
                    Item item = order.get(i);
                    float rate = flowItems.getFlowRate(item);
                    if(rate <= 0f) continue;
                    float segWidth = Math.min(filledWidth - segStart, filledWidth * (rate / totalRate));
                    if(segWidth > 0.25f){
                        if(ScissorStack.push(scissor.set(x + segStart, y, segWidth, height))){
                            Draw.color(item.color);
                            Draw.alpha(parentAlpha);
                            top.draw(x, y, drawTopW, height);
                            ScissorStack.pop();
                            drewSlice = true;
                        }
                        segStart += segWidth;
                    }
                    if(segStart >= filledWidth - 0.1f) break;
                }

                if(!drewSlice){
                    if(ScissorStack.push(scissor.set(x, y, filledWidth, height))){
                        Draw.color(Pal.items);
                        Draw.alpha(parentAlpha);
                        top.draw(x, y, drawTopW, height);
                        ScissorStack.pop();
                    }
                }
            }

            Draw.color();

            String text = formatTotalFluxBarText(totalRate, maxFlux, perSecUnit);
            Font font = Fonts.outline;
            GlyphLayout lay = Pools.obtain(GlyphLayout.class, GlyphLayout::new);
            lay.setText(font, text);

            font.setColor(1f, 1f, 1f, 1f);
            font.getCache().clear();
            font.getCache().addText(text, x + width / 2f - lay.width / 2f, y + height / 2f + lay.height / 2f + 1);
            font.getCache().draw(parentAlpha);

            Pools.free(lay);
        }
    }
}
