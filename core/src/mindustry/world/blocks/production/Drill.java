package mindustry.world.blocks.production;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.annotations.Annotations.*;
import mindustry.content.*;
import mindustry.entities.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.logic.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.consumers.*;
import mindustry.world.meta.*;

import static mindustry.Vars.*;

public class Drill extends Block{
    public float hardnessDrillMultiplier = 50f;

    protected final ObjectIntMap<Item> oreCount = new ObjectIntMap<>();
    protected final Seq<Item> itemArray = new Seq<>();

    /** Maximum tier of blocks this drill can mine. */
    public int tier;
    /** Base time to drill one ore, in frames. */
    public float drillTime = 300;
    /** How many times faster the drill will progress when boosted by liquid. */
    public float liquidBoostIntensity = 1.6f;
    /** Speed at which the drill speeds up. */
    public float warmupSpeed = 0.015f;
    /** Special exemption item that this drill can't mine. */
    public @Nullable Item blockedItem;
    /** Special exemption items that this drill can't mine. */
    public @Nullable Seq<Item> blockedItems;

    //return variables for countOre
    protected @Nullable Item returnItem;
    protected int returnCount;

    /** Whether to draw the item this drill is mining. */
    public boolean drawMineItem = true;
    /** Effect played when an item is produced. This is colored. */
    public Effect drillEffect = Fx.mine;
    /** Drill effect randomness. Block size by default. */
    public float drillEffectRnd = -1f;
    /** Chance of displaying the effect. Useful for extremely fast drills. */
    public float drillEffectChance = 0.02f;
    /** Speed the drill bit rotates at. */
    public float rotateSpeed = 2f;
    /** Effect randomly played while drilling. */
    public Effect updateEffect = Fx.pulverizeSmall;
    /** Chance the update effect will appear. */
    public float updateEffectChance = 0.02f;

    /** Multipliers of drill speed for each item. Defaults to 1. */
    public ObjectFloatMap<Item> drillMultipliers = new ObjectFloatMap<>();

    public boolean drawRim = false;
    public boolean drawSpinSprite = true;
    public Color heatColor = Color.valueOf("ff5512");
    public @Load("@-rim") TextureRegion rimRegion;
    public @Load("@-rotator") TextureRegion rotatorRegion;
    public @Load("@-top") TextureRegion topRegion;
    public @Load(value = "@-item", fallback = "drill-item-@size") TextureRegion itemRegion;

    public Drill(String name){
        super(name);
        update = true;
        solid = true;
        group = BlockGroup.drills;
        hasLiquids = true;
        hasItems = true;
        ambientSound = Sounds.loopDrill;
        ambientSoundVolume = 0.019f;
        //drills work in space I guess
        envEnabled |= Env.space;
        flags = EnumSet.of(BlockFlag.drill);
    }

    @Override
    public void init(){
        super.init();
        if(blockedItems == null && blockedItem != null){
            blockedItems = Seq.with(blockedItem);
        }
        if(drillEffectRnd < 0) drillEffectRnd = size;
        if(drillEffect != null) drillEffect.assignDedupGroup(mindustry.entities.Effect.DedupGroup.SHOOT);
        if(updateEffect != null) updateEffect.assignDedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);
    }

    @Override
    public void drawPlanConfig(BuildPlan plan, Eachable<BuildPlan> list){
        if(!plan.worldContext) return;
        Tile tile = plan.tile();
        if(tile == null) return;

        countOre(tile);
        if(returnItem == null || !drawMineItem) return;

        Draw.tint(returnItem.color);
        Draw.rect(itemRegion, plan.drawx(), plan.drawy());
        Draw.color();
    }

    /** Formats live drill speed as {@code actual/max} when a valid max is known, else {@code actual}. */
    public static String formatDrillSpeedRatio(float actual, float max){
        return max > 0f ? (Strings.fixed(actual, 2) + "/" + Strings.fixed(max, 2)) : Strings.fixed(actual, 2);
    }

    /** Resolves the color of the resource (liquid or item) used to boost a drill/crafter, or Pal.boostTo if none. */
    public static Color resolveBoosterColor(@Nullable Block block){
        if(block != null){
            Consume c = block.findConsumer(f -> f.booster && (f instanceof ConsumeLiquidBase || f instanceof ConsumeItems));
            if(c instanceof ConsumeLiquid cl && cl.liquid != null) return cl.liquid.color;
            if(c instanceof ConsumeLiquids cls && cls.liquids != null && cls.liquids.length > 0 && cls.liquids[0].liquid != null) return cls.liquids[0].liquid.color;
            if(c instanceof ConsumeItems ci && ci.items != null && ci.items.length > 0 && ci.items[0].item != null) return ci.items[0].item.color;
            if(c instanceof ConsumeLiquidFilter clf && content != null){
                for(Liquid l : content.liquids()){
                    if(clf.filter != null && clf.filter.get(l)) return l.color;
                }
            }
        }
        return Pal.boostTo;
    }

    private static final float[] tmpBoosterHsv = new float[3];

    /** Applies a minimum HSV brightness floor (plus gentle blue legibility lift) for boosted drill text. */
    public static Color brightenBoosterColor(@Nullable Color src, Color out){
        Color base = src != null ? src : Pal.boostTo;
        base.toHsv(tmpBoosterHsv);
        float h = tmpBoosterHsv[0];
        float s = tmpBoosterHsv[1];
        float v = Math.max(tmpBoosterHsv[2], 0.88f);
        if(h >= 205f && h <= 265f){
            v = Math.max(v, 0.96f);
            s = Math.min(s, 0.62f);
        }
        out.fromHsv(h, s, v);
        out.a = 1f;
        return out;
    }

    /** Formats single-row placement speed: {@code speed/boosted} (boosted in brightened booster resource color), or {@code speed}. */
    public static String formatDrillPlaceText(float actual, float boostMultiplier, @Nullable Color boosterColor){
        String base = Strings.fixed(actual, 2);
        if(boostMultiplier > 1.001f){
            String hex = brightenBoosterColor(boosterColor, Tmp.c3).toString();
            if(hex.length() > 6) hex = hex.substring(0, 6);
            return base + "/[#" + hex + "]" + Strings.fixed(actual * boostMultiplier, 2) + "[]";
        }
        return base;
    }

    @Override
    public void setBars(){
        super.setBars();

        addBar("drillspeed", (DrillBuild e) ->
             new Bar(() -> Core.bundle.format("bar.drillspeed",
                 formatDrillSpeedRatio(e.lastDrillSpeed * 60f * e.timeScale(), e.maxDrillSpeedPerSec())),
             () -> Pal.ammo, () -> {
                 float max = e.maxDrillSpeedPerSec();
                 return max > 0f ? Mathf.clamp((e.lastDrillSpeed * 60f * e.timeScale()) / max) : e.warmup;
             }));
    }

    public Item getDrop(Tile tile){
        return tile.drop();
    }

    @Override
    public boolean canPlaceOn(Tile tile, Team team, int rotation){
        if(isMultiblock()){
            for(Tile other : tile.getLinkedTilesAs(this, tempTiles)){
                if(canMine(other)){
                    return true;
                }
            }
            return false;
        }else{
            return canMine(tile);
        }
    }

    @Override
    public void drawPlace(int x, int y, int rotation, boolean valid){
        super.drawPlace(x, y, rotation, valid);

        Tile tile = world.tile(x, y);
        if(tile == null) return;

        countOre(tile);

        if(returnItem != null){
            float perTile = 60f / getDrillTime(returnItem);
            float actual = perTile * returnCount;
            float width = drawPlaceText(formatDrillPlaceText(actual, maxBoostMultiplier(), resolveBoosterColor(this)), x, y, valid ? Pal.accent : Pal.remove, false);
            float dx = x * tilesize + offset - width/2f - 4f, dy = y * tilesize + offset + size * tilesize / 2f + 5, s = iconSmall / 4f;
            Draw.mixcol(Color.darkGray, 1f);
            Draw.rect(returnItem.fullIcon, dx, dy - 1, s, s);
            Draw.reset();
            Draw.rect(returnItem.fullIcon, dx, dy, s, s);

            if(drawMineItem){
                Draw.color(returnItem.color);
                Draw.rect(itemRegion, tile.worldx() + offset, tile.worldy() + offset);
                Draw.color();
            }
        }else{
            Tile to = tile.getLinkedTilesAs(this, tempTiles).find(t -> t.drop() != null && (t.drop().hardness > tier || (blockedItems != null && blockedItems.contains(t.drop()))));
            Item item = to == null ? null : to.drop();
            if(item != null){
                drawPlaceText(Core.bundle.get("bar.drilltierreq"), x, y, valid);
            }
        }
    }

    public float getDrillTime(Item item){
        return (drillTime + hardnessDrillMultiplier * item.hardness) / drillMultipliers.get(item, 1f);
    }

    /** Maximum steady-state boost speed multiplier if this drill supports a booster consumer, else 1. */
    public float maxBoostMultiplier(){
        if(liquidBoostIntensity > 1f && findConsumer(f -> f instanceof ConsumeLiquidBase && f.booster) != null){
            return liquidBoostIntensity * liquidBoostIntensity;
        }
        return 1f;
    }

    @Override
    public void setStats(){
        super.setStats();

        stats.add(Stat.drillTier, StatValues.drillables(drillTime, hardnessDrillMultiplier, size * size, drillMultipliers, b -> b instanceof Floor f && !f.wallOre && f.itemDrop != null &&
            f.itemDrop.hardness <= tier && (blockedItems == null || !blockedItems.contains(f.itemDrop)) && (indexer.isBlockPresent(f) || state.isMenu())));

        stats.add(Stat.drillSpeed, 60f / drillTime * size * size, StatUnit.itemsSecond);

        if(liquidBoostIntensity != 1 && findConsumer(f -> f instanceof ConsumeLiquidBase && f.booster) instanceof ConsumeLiquidBase consBase){
            stats.remove(Stat.booster);
            stats.add(Stat.booster,
                StatValues.speedBoosters("{0}" + StatUnit.timesSpeed.localized(),
                consBase.amount,
                liquidBoostIntensity * liquidBoostIntensity, false, consBase::consumes)
            );
        }
    }

    @Override
    public TextureRegion[] icons(){
        return new TextureRegion[]{region, rotatorRegion, topRegion};
    }

    protected void countOre(Tile tile){
        returnItem = null;
        returnCount = 0;

        oreCount.clear();
        itemArray.clear();

        for(Tile other : tile.getLinkedTilesAs(this, tempTiles)){
            if(canMine(other)){
                oreCount.increment(getDrop(other), 0, 1);
            }
        }

        for(Item item : oreCount.keys()){
            itemArray.add(item);
        }

        itemArray.sort((item1, item2) -> {
            int type = Boolean.compare(!item1.lowPriority, !item2.lowPriority);
            if(type != 0) return type;
            int amounts = Integer.compare(oreCount.get(item1, 0), oreCount.get(item2, 0));
            if(amounts != 0) return amounts;
            return Integer.compare(item1.id, item2.id);
        });

        if(itemArray.size == 0){
            return;
        }

        returnItem = itemArray.peek();
        returnCount = oreCount.get(itemArray.peek(), 0);
    }

    public boolean canMine(Tile tile){
        if(tile == null || tile.block().isStatic()) return false;
        Item drops = tile.drop();
        return drops != null && drops.hardness <= tier && (blockedItems == null || !blockedItems.contains(drops));
    }

    public class DrillBuild extends Building{
        public float progress;
        public float warmup;
        public float timeDrilled;
        public float lastDrillSpeed;

        public int dominantItems;
        public Item dominantItem;

        /** Effective boost speed multiplier at this drill's current optional booster efficiency. */
        public float currentBoostMultiplier(){
            float s = Mathf.lerp(1f, liquidBoostIntensity, optionalEfficiency);
            return s * s;
        }

        /** Maximum drill speed (items/s) if all footprint tiles produced {@link #dominantItem} at current boost &amp; overdrive. */
        public float maxDrillSpeedPerSec(){
            if(dominantItem == null) return 0f;
            return (60f / getDrillTime(dominantItem)) * (size * size) * currentBoostMultiplier() * timeScale();
        }

        @Override
        public boolean shouldConsume(){
            return items.total() < itemCapacity && enabled && dominantItem != null;
        }

        @Override
        public boolean shouldAmbientSound(){
            return efficiency > 0.01f && items.total() < itemCapacity;
        }

        @Override
        public float ambientVolume(){
            return efficiency * (size * size) / 4f;
        }

        @Override
        public void drawSelect(){
            drawItemSelection(dominantItem);
        }

        @Override
        public void pickedUp(){
            dominantItem = null;
        }

        @Override
        public void onProximityUpdate(){
            super.onProximityUpdate();

            countOre(tile);
            dominantItem = returnItem;
            dominantItems = returnCount;
        }

        @Override
        public Object senseObject(LAccess sensor){
            if(sensor == LAccess.firstItem) return dominantItem;
            return super.senseObject(sensor);
        }

        @Override
        public void updateTile(){
            if(timer(timerDump, dumpTime / timeScale)){
                dump(dominantItem != null && items.has(dominantItem) ? dominantItem : null);
            }

            if(dominantItem == null){
                return;
            }

            timeDrilled += warmup * delta();

            float delay = getDrillTime(dominantItem);

            if(items.total() < itemCapacity && dominantItems > 0 && efficiency > 0){
                float speed = Mathf.lerp(1f, liquidBoostIntensity, optionalEfficiency) * efficiency;

                lastDrillSpeed = (speed * dominantItems * warmup) / delay;
                warmup = Mathf.approachDelta(warmup, speed, warmupSpeed);
                progress += delta() * dominantItems * speed * warmup;

                if(Mathf.chanceDelta(updateEffectChance * warmup))
                    updateEffect.at(x + Mathf.range(size * 2f), y + Mathf.range(size * 2f));
            }else{
                lastDrillSpeed = 0f;
                warmup = Mathf.approachDelta(warmup, 0f, warmupSpeed);
                return;
            }

            if(dominantItems > 0 && progress >= delay && items.total() < itemCapacity){
                int amount = (int)(progress / delay);
                for(int i = 0; i < amount; i++){
                    offload(dominantItem);
                }

                progress %= delay;

                if(wasVisible && Mathf.chanceDelta(drillEffectChance * warmup)) drillEffect.at(x + Mathf.range(drillEffectRnd), y + Mathf.range(drillEffectRnd), dominantItem.color);
            }
        }

        @Override
        public float progress(){
            return dominantItem == null ? 0f : Mathf.clamp(progress / getDrillTime(dominantItem));
        }

        @Override
        public double sense(LAccess sensor){
            if(sensor == LAccess.progress && dominantItem != null) return progress;
            return super.sense(sensor);
        }

        @Override
        public void drawCracks(){}

        public void drawDefaultCracks(){
            super.drawCracks();
        }

        @Override
        public void draw(){
            float s = 0.3f;
            float ts = 0.6f;

            if(getClass() == DrillBuild.class && minfo.mod == null && renderer != null && renderer.instanced.isBlockLayerActive(Layer.block)){
                boolean needRim = drawRim && warmup > 0.001f;
                boolean needItem = dominantItem != null && drawMineItem;
                int afterSlots = (drawSpinSprite ? 2 : 1) + 1 + (needItem ? 1 : 0);
                boolean regionsOk = region != null && region.texture != null
                    && rotatorRegion != null && rotatorRegion.texture != null
                    && topRegion != null && topRegion.texture != null
                    && (!needRim || (rimRegion != null && rimRegion.texture != null))
                    && (!needItem || (itemRegion != null && itemRegion.texture != null));
                if(regionsOk
                    && renderer.instanced.canAcceptBlockBase(1)
                    && (!needRim || renderer.instanced.canAcceptBlockAfterCracksAdditive(1))
                    && renderer.instanced.canAcceptBlockAfterCracks(afterSlots)){
                    renderer.instanced.addBlockBase(region, x, y);
                    if(damaged()){
                        Draw.z(Layer.blockCracks);
                        drawDefaultCracks();
                        Draw.z(Layer.block);
                    }
                    if(needRim){
                        float rimAlpha = warmup * ts * (1f - s + Mathf.absin(Time.time, 3f, s));
                        if(rimAlpha >= 1f / 255f){
                            renderer.instanced.addBlockAfterCracksAdditive(rimRegion, x, y, 0f, heatColor.r, heatColor.g, heatColor.b, rimAlpha);
                        }
                    }
                    float rot = timeDrilled * rotateSpeed;
                    if(drawSpinSprite){
                        renderer.instanced.addBlockAfterCracksSpin(rotatorRegion, x, y, rot, 1f, 1f, 1f, 1f);
                    }else{
                        renderer.instanced.addBlockAfterCracks(rotatorRegion, x, y, rot, 1f, 1f, 1f, 1f);
                    }
                    renderer.instanced.addBlockAfterCracks(topRegion, x, y, 0f, 1f, 1f, 1f, 1f);
                    if(needItem){
                        Color ic = dominantItem.color;
                        renderer.instanced.addBlockAfterCracks(itemRegion, x, y, 0f, ic.r, ic.g, ic.b, ic.a);
                    }
                    return;
                }
            }

            Draw.rect(region, x, y);
            Draw.z(Layer.blockCracks);
            drawDefaultCracks();

            Draw.z(Layer.blockAfterCracks);
            if(drawRim){
                Draw.color(heatColor);
                Draw.alpha(warmup * ts * (1f - s + Mathf.absin(Time.time, 3f, s)));
                Draw.blend(Blending.additive);
                Draw.rect(rimRegion, x, y);
                Draw.blend();
                Draw.color();
            }

            if(drawSpinSprite){
                Drawf.spinSprite(rotatorRegion, x, y, timeDrilled * rotateSpeed);
            }else{
                Draw.rect(rotatorRegion, x, y, timeDrilled * rotateSpeed);
            }

            Draw.rect(topRegion, x, y);

            if(dominantItem != null && drawMineItem){
                Draw.color(dominantItem.color);
                Draw.rect(itemRegion, x, y);
                Draw.color();
            }
        }

        @Override
        public byte version(){
            return 1;
        }

        @Override
        public void write(Writes write){
            super.write(write);
            write.f(progress);
            write.f(warmup);
        }

        @Override
        public void read(Reads read, byte revision){
            super.read(read, revision);
            if(revision >= 1){
                progress = read.f();
                warmup = read.f();
            }
        }
    }

}
