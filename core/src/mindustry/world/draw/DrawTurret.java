package mindustry.world.draw;

import arc.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.ctype.*;
import mindustry.entities.part.*;
import mindustry.entities.units.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.defense.turrets.Turret.*;

import java.util.*;

import static mindustry.Vars.*;

/** Extend to implement custom drawing behavior for a turret. */
public class DrawTurret extends DrawBlock{
    protected static final Rand rand = new Rand();

    public Seq<DrawPart> parts = new Seq<>();
    public ObjectMap<UnlockableContent, DrawPart[]> ammoParts = new ObjectMap<>();
    /** Prefix to use when loading base region. */
    public String basePrefix = "";
    /** Overrides the liquid to draw in the liquid region. */
    public @Nullable Liquid liquidDraw;
    public float turretLayer = Layer.turret, shadowLayer = Layer.turret - 0.5f, heatLayer = Layer.turretHeat;
    public TextureRegion base, liquid, top, heat, preview, outline;

    private transient boolean partsCacheBuilt;
    private transient int cachedPartsSize = -1, cachedAmmoPartsSize = -1;
    private transient boolean cachedPartsInstancedOk;
    private transient RegionPart[] instancedUnderParts = {};
    private transient RegionPart[] instancedOverParts = {};
    private transient int instancedUnderSlots, instancedOverSlots;

    public DrawTurret(String basePrefix){
        this.basePrefix = basePrefix;
    }

    public DrawTurret(){
    }

    /** Format: [unlockableContent1, seq1, unlockableContent2, seq2...] */
    public void setAmmoParts(Object... objects){
        for(int i = 0; i < objects.length; i+= 2){
            ammoParts.put((UnlockableContent)objects[i], ((Seq<DrawPart>)objects[i + 1]).toArray(DrawPart.class));
        }
    }

    @Override
    public void getRegionsToOutline(Block block, Seq<TextureRegion> out){
        for(var part : parts){
            part.getOutlines(out);
        }

        for(var parts : ammoParts.values()){
            for(var part : parts){
                part.getOutlines(out);
            }
        }

        if(block.region.found() && !(block.outlinedIcon > 0 && block.outlinedIcon < block.getGeneratedIcons().length && block.getGeneratedIcons()[block.outlinedIcon].equals(block.region))){
            out.add(block.region);
        }

        block.resetGeneratedIcons();
    }

    @Override
    public void drawPlan(Block block, BuildPlan plan, Eachable<BuildPlan> list){
        Draw.rect(base, plan.drawx(), plan.drawy());
        Draw.rect(preview, plan.drawx(), plan.drawy(), block.rotate ? plan.rotation * 90f - 90f : 0f);
        if(top.found()){
            Draw.rect(top, plan.drawx(), plan.drawy(), block.rotate ? plan.rotation * 90f - 90f : 0f);
        }
    }

    @Override
    public void draw(Building build){
        Turret turret = (Turret)build.block;
        TurretBuild tb = (TurretBuild)build;
        boolean instanced = renderer != null && renderer.instanced.isActive();

        if(!instanced || !renderer.instanced.isBlockLayerActive(Layer.block) || !renderer.instanced.addBlockBase(base, build.x, build.y)){
            Draw.rect(base, build.x, build.y);
            Draw.color();
        }

        float rx = build.x + tb.recoilOffset.x;
        float ry = build.y + tb.recoilOffset.y;
        float rot = tb.drawrot();

        if(!instanced || Math.abs(shadowLayer - (Layer.turret - 0.5f)) >= 0.001f || !renderer.instanced.addTurretShadow(preview, rx - turret.elevation, ry - turret.elevation, rot, Pal.shadow)){
            Draw.z(shadowLayer);
            Drawf.shadow(preview, rx - turret.elevation, ry - turret.elevation, rot);
        }

        Draw.z(turretLayer);
        boolean canInstanceParts = instanced
            && usesInstancedTurretBody()
            && Math.abs(turretLayer - Layer.turret) < 0.001f
            && renderer.instanced.isBlockLayerActive(Layer.turret)
            && renderer.instanced.canAcceptTurretParts(instancedUnderSlots, instancedOverSlots);

        drawTurret(turret, tb);
        drawHeat(turret, tb);

        if(parts.size > 0){
            if(outline.found()){
                //draw outline under everything when parts are involved
                if(!instanced || Math.abs(turretLayer - Layer.turret) >= 0.001f || !renderer.instanced.addTurretOutline(outline, rx, ry, rot)){
                    Draw.z(turretLayer - 0.01f);
                    Draw.rect(outline, rx, ry, rot);
                    Draw.z(turretLayer);
                }
            }

            float progress = tb.progress();

            //TODO no smooth reload
            var params = DrawPart.params.set(build.warmup(), 1f - progress, 1f - progress, tb.heat, tb.curRecoil, tb.charge, rx, ry, tb.rotation);

            if(canInstanceParts){
                for(var rp : instancedUnderParts){
                    params.setRecoil(rp.recoilIndex >= 0 && tb.curRecoils != null ? tb.curRecoils[rp.recoilIndex] : tb.curRecoil);
                    rp.drawTurretInstanced(params);
                }
                for(var rp : instancedOverParts){
                    params.setRecoil(rp.recoilIndex >= 0 && tb.curRecoils != null ? tb.curRecoils[rp.recoilIndex] : tb.curRecoil);
                    rp.drawTurretInstanced(params);
                }
            }else{
                for(var part : parts){
                    params.setRecoil(part.recoilIndex >= 0 && tb.curRecoils != null ? tb.curRecoils[part.recoilIndex] : tb.curRecoil);
                    part.draw(params);
                }
            }
        }
        if(ammoParts.size > 0 && tb.getAmmoContent() != null){
            float progress = tb.progress();
            var params = DrawPart.params.set(build.warmup(), 1f - progress, 1f - progress, tb.heat, tb.curRecoil, tb.charge, rx, ry, tb.rotation);

            var parts = ammoParts.get(tb.getAmmoContent());
            if(parts != null){
                for(var part : parts){
                    params.setRecoil(part.recoilIndex >= 0 && tb.curRecoils != null ? tb.curRecoils[part.recoilIndex] : tb.curRecoil);
                    part.draw(params);
                }
            }
        }
    }

    private void ensurePartsInstancingCache(){
        if(partsCacheBuilt && cachedPartsSize == parts.size && cachedAmmoPartsSize == ammoParts.size) return;
        cachedPartsSize = parts.size;
        cachedAmmoPartsSize = ammoParts.size;
        partsCacheBuilt = true;
        instancedUnderSlots = 0;
        instancedOverSlots = 0;
        if(ammoParts.size > 0){
            cachedPartsInstancedOk = false;
            instancedUnderParts = new RegionPart[0];
            instancedOverParts = new RegionPart[0];
            return;
        }
        int underCount = 0, overCount = 0;
        for(int i = 0; i < parts.size; i++){
            if(!(parts.get(i) instanceof RegionPart rp) || !rp.canInstanceForTurret()){
                cachedPartsInstancedOk = false;
                instancedUnderParts = new RegionPart[0];
                instancedOverParts = new RegionPart[0];
                return;
            }
            if(rp.isInstancedUnderTurret()){
                underCount++;
                instancedUnderSlots += rp.maxInstancedPartSlots();
            }else{
                overCount++;
                instancedOverSlots += rp.maxInstancedPartSlots();
            }
        }
        RegionPart[] underArr = new RegionPart[underCount];
        RegionPart[] overArr = new RegionPart[overCount];
        int ui = 0, oi = 0;
        for(int i = 0; i < parts.size; i++){
            RegionPart rp = (RegionPart)parts.get(i);
            if(rp.isInstancedUnderTurret()){
                underArr[ui++] = rp;
            }else{
                overArr[oi++] = rp;
            }
        }
        Arrays.sort(underArr, (a, b) -> Float.compare(a.layerOffset, b.layerOffset));
        Arrays.sort(overArr, (a, b) -> Float.compare(a.layerOffset, b.layerOffset));
        instancedUnderParts = underArr;
        instancedOverParts = overArr;
        cachedPartsInstancedOk = true;
    }

    public boolean usesInstancedTurretBody(){
        ensurePartsInstancingCache();
        return cachedPartsInstancedOk;
    }

    public void drawTurret(Turret block, TurretBuild build){
        boolean instanced = usesInstancedTurretBody()
            && renderer != null
            && renderer.instanced.isBlockLayerActive(Layer.turret)
            && Math.abs(turretLayer - Layer.turret) < 0.001f
            && renderer.instanced.canAcceptTurretParts(instancedUnderSlots, instancedOverSlots);
        float rx = build.x + build.recoilOffset.x;
        float ry = build.y + build.recoilOffset.y;
        float rot = build.drawrot();

        if(block.region.found()){
            if(!instanced || !renderer.instanced.addTurretBody(block.region, rx, ry, rot)){
                Draw.rect(block.region, rx, ry, rot);
            }
        }

        if(liquid.found()){
            Liquid toDraw = liquidDraw == null ? build.liquids.current() : liquidDraw;
            float alpha = build.liquids.get(toDraw) / block.liquidCapacity;
            if(alpha >= 1f / 255f){
                if(!instanced || !renderer.instanced.addTurretLiquid(liquid, rx, ry, rot, toDraw.color.r, toDraw.color.g, toDraw.color.b, alpha)){
                    Drawf.liquid(liquid, rx, ry, alpha, toDraw.color.write(Tmp.c1).a(1f), rot);
                }
            }
        }

        if(top.found()){
            if(!instanced || !renderer.instanced.addTurretTop(top, rx, ry, rot)){
                Draw.rect(top, rx, ry, rot);
            }
        }
    }

    public void drawHeat(Turret block, TurretBuild build){
        if(build.heat <= 0.00001f || !heat.found()) return;

        Drawf.additive(heat, block.heatColor.write(Tmp.c1).a(build.heat), build.x + build.recoilOffset.x, build.y + build.recoilOffset.y, build.drawrot(), heatLayer);
    }

    /** Load any relevant texture regions. */
    @Override
    public void load(Block block){
        if(!(block instanceof Turret)) throw new ClassCastException("This drawer can only be used on turrets.");

        preview = Core.atlas.find(block.name + "-preview", block.region);
        outline = Core.atlas.find(block.name + "-outline");
        liquid = Core.atlas.find(block.name + "-liquid");
        top = Core.atlas.find(block.name + "-top");
        heat = Core.atlas.find(block.name + "-heat");
        base = Core.atlas.find(block.name + "-base");

        for(var part : parts){
            part.turretShading = true;
            part.load(block.name);
        }

        for(var parts : ammoParts.values()){
            for(var part : parts){
                part.turretShading = true;
                part.load(block.name);
            }
        }

        //TODO test this for mods, e.g. exotic
        if(!base.found() && block.minfo.mod != null) base = Core.atlas.find(block.minfo.mod.name + "-" + basePrefix + "block-" + block.size);
        if(!base.found()) base = Core.atlas.find(basePrefix + "block-" + block.size);
    }

    /** @return the generated icons to be used for this block. */
    @Override
    public TextureRegion[] icons(Block block){
        return top.found() ? new TextureRegion[]{base, preview, top} : new TextureRegion[]{base, preview};
    }
}
