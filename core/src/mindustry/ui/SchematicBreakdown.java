package mindustry.ui;

import arc.*;
import arc.graphics.*;
import arc.math.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.consumers.*;

import static mindustry.Vars.*;

/**
 * Unified breakdown calculator &amp; compact UI renderer for Schematics, held build plans, and
 * drag-selected map regions: building counts, material costs vs. core stock, net power, and
 * item/liquid production &amp; consumption rates.
 */
public final class SchematicBreakdown{

    public static final class BlockCount{
        public final Block block;
        public final int count;
        public final int unitCostWeight;

        public BlockCount(Block block, int count){
            this.block = block;
            this.count = count;
            int weight = 0;
            if(block.requirements != null){
                for(ItemStack req : block.requirements){
                    weight += req.amount;
                }
            }
            this.unitCostWeight = weight;
        }
    }

    public static final class RateEntry<T>{
        public final T content;
        public final float perSecond;

        public RateEntry(T content, float perSecond){
            this.content = content;
            this.perSecond = perSecond;
        }
    }

    public final Seq<BlockCount> buildings = new Seq<>();
    public final Seq<ItemStack> costs = new Seq<>();
    public final Seq<RateEntry<Item>> itemRates = new Seq<>();
    public final Seq<RateEntry<Liquid>> liquidRates = new Seq<>();
    public int totalBuildings;
    public float powerProductionPerSec;
    public float powerConsumptionPerSec;

    public float netPowerPerSec(){
        return powerProductionPerSec - powerConsumptionPerSec;
    }

    public boolean isEmpty(){
        return totalBuildings == 0;
    }

    public static SchematicBreakdown fromSchematic(@Nullable Schematic schem){
        if(schem == null || schem.tiles == null || schem.tiles.isEmpty()){
            return new SchematicBreakdown();
        }
        ObjectIntMap<Block> counts = new ObjectIntMap<>();
        for(int i = 0; i < schem.tiles.size; i++){
            Schematic.Stile st = schem.tiles.get(i);
            if(st != null && st.block != null){
                counts.increment(st.block, 0, 1);
            }
        }
        return buildFromCounts(counts);
    }

    public static SchematicBreakdown fromPlans(@Nullable Seq<BuildPlan> plans){
        if(plans == null || plans.isEmpty()){
            return new SchematicBreakdown();
        }
        ObjectIntMap<Block> counts = new ObjectIntMap<>();
        for(int i = 0; i < plans.size; i++){
            BuildPlan p = plans.get(i);
            if(p != null && !p.breaking && p.block != null){
                counts.increment(p.block, 0, 1);
            }
        }
        return buildFromCounts(counts);
    }

    public static SchematicBreakdown fromRegion(int x1, int y1, int x2, int y2){
        if(world == null || world.tiles == null) return new SchematicBreakdown();
        int minX = Mathf.clamp(Math.min(x1, x2), 0, world.width() - 1);
        int maxX = Mathf.clamp(Math.max(x1, x2), 0, world.width() - 1);
        int minY = Mathf.clamp(Math.min(y1, y2), 0, world.height() - 1);
        int maxY = Mathf.clamp(Math.max(y1, y2), 0, world.height() - 1);

        ObjectIntMap<Block> counts = new ObjectIntMap<>();
        IntSet seenBuilds = new IntSet();
        for(int x = minX; x <= maxX; x++){
            for(int y = minY; y <= maxY; y++){
                Tile tile = world.tile(x, y);
                if(tile == null) continue;
                Building b = tile.build;
                if(b != null && b.block != null && b.block.isVisible() && (player == null || b.team == player.team())){
                    if(seenBuilds.add(b.pos())){
                        counts.increment(b.block, 0, 1);
                    }
                }
            }
        }
        return buildFromCounts(counts);
    }

    public static SchematicBreakdown buildFromCounts(ObjectIntMap<Block> counts){
        SchematicBreakdown out = new SchematicBreakdown();
        if(counts == null || counts.isEmpty()) return out;

        float costMult = (state != null && state.isGame() && state.rules != null) ? state.rules.buildCostMultiplier : 1f;
        ObjectIntMap<Item> costMap = new ObjectIntMap<>();
        ObjectFloatMap<Item> itemRateMap = new ObjectFloatMap<>();
        ObjectFloatMap<Liquid> liquidRateMap = new ObjectFloatMap<>();

        for(var entry : counts.entries()){
            Block b = entry.key;
            int count = entry.value;
            if(b == null || count <= 0) continue;

            out.totalBuildings += count;
            out.buildings.add(new BlockCount(b, count));

            if(b.requirements != null){
                for(ItemStack req : b.requirements){
                    int amt = Math.max(0, Mathf.round(req.amount * costMult)) * count;
                    if(amt > 0) costMap.increment(req.item, 0, amt);
                }
            }

            // Power production & consumption (per second)
            if(b.consPower != null && !b.consPower.buffered){
                out.powerConsumptionPerSec += b.consPower.usage * 60f * count;
            }
            if(b instanceof PowerGenerator pg && pg.powerProduction > 0f){
                out.powerProductionPerSec += pg.powerProduction * 60f * count;
            }

            // Item & liquid production/consumption rates (per second)
            accumulateBlockRates(b, count, itemRateMap, liquidRateMap);
        }

        // Sort buildings: heaviest/highest-tier machines first, then count descending, then name
        out.buildings.sort((a, b) -> {
            int cmp = Integer.compare(b.unitCostWeight, a.unitCostWeight);
            if(cmp != 0) return cmp;
            cmp = Integer.compare(b.count, a.count);
            if(cmp != 0) return cmp;
            return a.block.name.compareTo(b.block.name);
        });

        for(var e : costMap.entries()){
            if(e.value > 0) out.costs.add(new ItemStack(e.key, e.value));
        }
        out.costs.sort((a, b) -> Integer.compare(b.amount, a.amount));

        for(var e : itemRateMap.entries()){
            if(Math.abs(e.value) >= 0.005f) out.itemRates.add(new RateEntry<>(e.key, e.value));
        }
        out.itemRates.sort((a, b) -> {
            // Outputs (+) first, then inputs (-), each sorted by magnitude descending
            boolean aPos = a.perSecond > 0f, bPos = b.perSecond > 0f;
            if(aPos != bPos) return aPos ? -1 : 1;
            return Float.compare(Math.abs(b.perSecond), Math.abs(a.perSecond));
        });

        for(var e : liquidRateMap.entries()){
            if(Math.abs(e.value) >= 0.05f) out.liquidRates.add(new RateEntry<>(e.key, e.value));
        }
        out.liquidRates.sort((a, b) -> {
            boolean aPos = a.perSecond > 0f, bPos = b.perSecond > 0f;
            if(aPos != bPos) return aPos ? -1 : 1;
            return Float.compare(Math.abs(b.perSecond), Math.abs(a.perSecond));
        });

        return out;
    }

    private static void accumulateBlockRates(Block b, int count, ObjectFloatMap<Item> items, ObjectFloatMap<Liquid> liquids){
        float cycleTicks = 0f;

        if(b instanceof GenericCrafter gc){
            cycleTicks = gc.craftTime;
            if(cycleTicks > 0f){
                float cyclesPerSec = (60f / cycleTicks) * count;
                if(gc.outputItems != null && gc.outputItems.length > 0){
                    for(ItemStack s : gc.outputItems){
                        addFloat(items, s.item, s.amount * cyclesPerSec);
                    }
                }else if(gc.outputItem != null){
                    addFloat(items, gc.outputItem.item, gc.outputItem.amount * cyclesPerSec);
                }
            }
            if(gc.outputLiquids != null && gc.outputLiquids.length > 0){
                for(LiquidStack ls : gc.outputLiquids){
                    addFloat(liquids, ls.liquid, ls.amount * 60f * count);
                }
            }else if(gc.outputLiquid != null){
                addFloat(liquids, gc.outputLiquid.liquid, gc.outputLiquid.amount * 60f * count);
            }
        }else if(b instanceof ConsumeGenerator cg){
            cycleTicks = cg.itemDuration;
            if(cg.outputLiquid != null){
                addFloat(liquids, cg.outputLiquid.liquid, cg.outputLiquid.amount * 60f * count);
            }
        }else if(b instanceof ImpactReactor ir){
            cycleTicks = ir.itemDuration;
        }else if(b instanceof NuclearReactor nr){
            cycleTicks = nr.itemDuration;
        }else if(b instanceof SolidPump sp){
            if(sp.result != null && sp.pumpAmount > 0f){
                addFloat(liquids, sp.result, sp.pumpAmount * 60f * count);
            }
        }

        if(b.consumers == null) return;
        for(Consume c : b.consumers){
            if(c == null || c.optional || c.booster) continue;
            if(c instanceof ConsumeItems ci && cycleTicks > 0f && ci.items != null){
                float cyclesPerSec = (60f / cycleTicks) * count;
                for(ItemStack s : ci.items){
                    addFloat(items, s.item, -s.amount * cyclesPerSec);
                }
            }else if(c instanceof ConsumeLiquid cl && cl.liquid != null){
                if(c.update || b instanceof NuclearReactor){
                    addFloat(liquids, cl.liquid, -cl.amount * 60f * count);
                }else if(cycleTicks > 0f){
                    addFloat(liquids, cl.liquid, -cl.amount * (60f / cycleTicks) * count);
                }
            }else if(c instanceof ConsumeLiquids cls && cls.liquids != null){
                if(c.update || b instanceof NuclearReactor){
                    for(LiquidStack ls : cls.liquids){
                        addFloat(liquids, ls.liquid, -ls.amount * 60f * count);
                    }
                }else if(cycleTicks > 0f){
                    float cyclesPerSec = (60f / cycleTicks) * count;
                    for(LiquidStack ls : cls.liquids){
                        addFloat(liquids, ls.liquid, -ls.amount * cyclesPerSec);
                    }
                }
            }
        }
    }

    private static <T> void addFloat(ObjectFloatMap<T> map, @Nullable T key, float delta){
        if(key == null || Math.abs(delta) < 1e-6f) return;
        map.put(key, map.get(key, 0f) + delta);
    }

    public void buildInto(Table container, boolean compact, boolean includeCosts){
        buildInto(container, compact, includeCosts, compact ? 4 : 5);
    }

    /**
     * Builds a clean, compact breakdown UI (Building Counts, Material Costs vs. Core Stock,
     * and Net Power / Item &amp; Liquid Rates footer) into {@code container}.
     */
    public void buildInto(Table container, boolean compact, boolean includeCosts, int cols){
        container.left();
        if(isEmpty()) return;

        // 1. Building counts
        int maxBuildingChips = compact ? 8 : buildings.size;
        int safeCols = Math.max(2, cols);
        container.add("[lightgray]" + Core.bundle.format("schematic.breakdown.buildings", totalBuildings) + "[]", Styles.outlineLabel)
            .left().fontScale(compact ? 0.84f : 0.90f).padBottom(3f).row();

        container.table(bt -> {
            bt.left();
            int shown = Math.min(buildings.size, maxBuildingChips);
            for(int i = 0; i < shown; i++){
                BlockCount bc = buildings.get(i);
                bt.table(chip -> {
                    chip.left();
                    chip.image(bc.block.uiIcon).size(compact ? 20f : 22f).padRight(3f);
                    chip.add("x" + bc.count, Styles.outlineLabel).fontScale(compact ? 0.84f : 0.88f).color(Color.white);
                }).left().padRight(8f).padBottom(3f).tooltip(bc.block.localizedName + " x" + bc.count);
                if((i + 1) % safeCols == 0) bt.row();
            }
            if(buildings.size > shown){
                int rest = 0;
                for(int i = shown; i < buildings.size; i++) rest += buildings.get(i).count;
                bt.add("[lightgray]+" + (buildings.size - shown) + " (" + rest + ")[]", Styles.outlineLabel)
                    .fontScale(0.80f).left().padLeft(2f);
            }
        }).left().padBottom(includeCosts || hasRatesOrPower() ? 5f : 0f).row();

        // 2. Material costs vs. core stock (optional when caller already renders its own cost table)
        if(includeCosts && !costs.isEmpty()){
            int costCols = Math.min(safeCols, 3);
            container.table(ct -> {
                ct.left();
                for(int i = 0; i < costs.size; i++){
                    ItemStack s = costs.get(i);
                    ct.table(cell -> {
                        cell.left();
                        cell.image(s.item.uiIcon).size(compact ? 18f : 20f).padRight(2f);
                        cell.label(() -> formatCostVsCore(s, compact)).style(Styles.outlineLabel).fontScale(compact ? 0.82f : 0.86f);
                    }).left().padRight(8f).padBottom(3f);
                    if((i + 1) % costCols == 0) ct.row();
                }
            }).left().padBottom(hasRatesOrPower() ? 5f : 0f).row();
        }

        // 3. Compact Net Power + Item/Liquid Rates footer
        if(hasRatesOrPower()){
            container.table(ft -> {
                ft.left();
                if(!Mathf.zero(powerProductionPerSec) || !Mathf.zero(powerConsumptionPerSec)){
                    float net = netPowerPerSec();
                    Color pcol = net >= 0f ? Pal.powerLight : Pal.remove;
                    ft.table(p -> {
                        p.left();
                        p.image(Icon.powerSmall).size(16f).color(pcol).padRight(2f);
                        p.add((net >= 0f ? "+" : "") + Strings.autoFixed(net, 1) + "/s", Styles.outlineLabel)
                            .color(pcol).fontScale(compact ? 0.82f : 0.88f);
                    }).left().padBottom(3f).row();
                }
                int maxRates = compact ? 4 : 12;
                int shownRates = 0;
                int rateCols = Math.min(safeCols, 3);
                if(!itemRates.isEmpty() || !liquidRates.isEmpty()){
                    ft.table(rt -> {
                        rt.left();
                        int rCount = 0;
                        for(int i = 0; i < itemRates.size && rCount < maxRates; i++, rCount++){
                            RateEntry<Item> r = itemRates.get(i);
                            Color rcol = r.perSecond >= 0f ? Pal.heal : Pal.remove;
                            rt.table(rc -> {
                                rc.left();
                                rc.image(r.content.uiIcon).size(16f).padRight(2f);
                                rc.add((r.perSecond >= 0f ? "+" : "") + Strings.autoFixed(r.perSecond, 1) + "/s", Styles.outlineLabel)
                                    .color(rcol).fontScale(compact ? 0.80f : 0.84f);
                            }).left().padRight(7f).padBottom(2f);
                            if((rCount + 1) % rateCols == 0) rt.row();
                        }
                        for(int i = 0; i < liquidRates.size && rCount < maxRates; i++, rCount++){
                            RateEntry<Liquid> r = liquidRates.get(i);
                            Color rcol = r.perSecond >= 0f ? Pal.heal : Pal.remove;
                            rt.table(rc -> {
                                rc.left();
                                rc.image(r.content.uiIcon).size(16f).padRight(2f);
                                rc.add((r.perSecond >= 0f ? "+" : "") + Strings.autoFixed(r.perSecond, 1) + "/s", Styles.outlineLabel)
                                    .color(rcol).fontScale(compact ? 0.80f : 0.84f);
                            }).left().padRight(7f).padBottom(2f);
                            if((rCount + 1) % rateCols == 0) rt.row();
                        }
                    }).left();
                }
            }).left().row();
        }
    }

    public boolean hasRatesOrPower(){
        return !Mathf.zero(powerProductionPerSec) || !Mathf.zero(powerConsumptionPerSec)
            || !itemRates.isEmpty() || !liquidRates.isEmpty();
    }

    private static String formatCostVsCore(ItemStack s, boolean compact){
        Building core = player != null ? player.core() : null;
        if(core == null || state == null || state.isMenu() || state.rules.infiniteResources || core.items.has(s.item, s.amount)){
            return "[lightgray]" + UI.formatAmount(s.amount);
        }
        int have = core.items.get(s.item);
        return compact
            ? "[scarlet]" + UI.formatAmount(s.amount)
            : "[scarlet]" + UI.formatAmount(have) + "[lightgray]/" + UI.formatAmount(s.amount);
    }
}
