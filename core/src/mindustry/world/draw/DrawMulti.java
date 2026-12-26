package mindustry.world.draw;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.entities.units.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.liquid.*;
import mindustry.world.blocks.production.Pump.*;

import static mindustry.Vars.*;

/** combined several DrawBlocks into one */
public class DrawMulti extends DrawBlock{
    public DrawBlock[] drawers = {};
    private transient @Nullable DrawBlock[] cachedInstancedDrawers;
    private transient boolean cachedInstancedMethodsOk;

    public DrawMulti(){
    }

    public DrawMulti(DrawBlock... drawers){
        this.drawers = drawers;
    }

    public DrawMulti(Seq<DrawBlock> drawers){
        this.drawers = drawers.toArray(DrawBlock.class);
    }

    @Override
    public void getRegionsToOutline(Block block, Seq<TextureRegion> out){
        for(var draw : drawers){
            draw.getRegionsToOutline(block, out);
        }
    }

    @Override
    public void draw(Building build){
        for(var draw : drawers){
            draw.draw(build);
        }
    }

    @Override
    public void drawPlan(Block block, BuildPlan plan, Eachable<BuildPlan> list){
        for(var draw : drawers){
            draw.drawPlan(block, plan, list);
        }
    }

    @Override
    public void drawLight(Building build){
        for(var draw : drawers){
            draw.drawLight(build);
        }
    }

    @Override
    public void load(Block block){
        for(var draw : drawers){
            draw.load(block);
        }
    }

    @Override
    public TextureRegion[] icons(Block block){
        var result = new Seq<TextureRegion>();
        for(var draw : drawers){
            result.addAll(draw.icons(block));
        }
        return result.toArray(TextureRegion.class);
    }

    private static boolean hasDefaultDrawMethod(DrawBlock d, Class<?> base){
        if(d.getClass() == base) return true;
        try{
            return d.getClass().getMethod("draw", Building.class).getDeclaringClass() == base;
        }catch(Throwable ignored){
            return false;
        }
    }

    public boolean canUseBlockLayerInstancing(){
        if(drawers == null || drawers.length == 0) return false;
        if(cachedInstancedDrawers != drawers){
            boolean ok = true;
            int plasmaCount = 0;
            for(var d : drawers){
                if(d instanceof DrawDefault){
                    if(!hasDefaultDrawMethod(d, DrawDefault.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawRegion){
                    if(!hasDefaultDrawMethod(d, DrawRegion.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawPower){
                    if(!hasDefaultDrawMethod(d, DrawPower.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawLiquidTile){
                    if(plasmaCount > 0 || !hasDefaultDrawMethod(d, DrawLiquidTile.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawPumpLiquid){
                    if(!hasDefaultDrawMethod(d, DrawPumpLiquid.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawLiquidRegion){
                    if(!hasDefaultDrawMethod(d, DrawLiquidRegion.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawBlurSpin){
                    if(!hasDefaultDrawMethod(d, DrawBlurSpin.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawWarmupRegion){
                    if(!hasDefaultDrawMethod(d, DrawWarmupRegion.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawGlowRegion){
                    if(!hasDefaultDrawMethod(d, DrawGlowRegion.class)){
                        ok = false;
                        break;
                    }
                }else if(d instanceof DrawPlasma){
                    plasmaCount++;
                    if(plasmaCount > 1 || !hasDefaultDrawMethod(d, DrawPlasma.class)){
                        ok = false;
                        break;
                    }
                }else{
                    ok = false;
                    break;
                }
            }
            cachedInstancedMethodsOk = ok;
            cachedInstancedDrawers = drawers;
        }
        if(!cachedInstancedMethodsOk) return false;
        for(var d : drawers){
            if(d instanceof DrawRegion dr && dr.layer > 0f) return false;
            if(d instanceof DrawPower dp && dp.layer > 0f) return false;
            if(d instanceof DrawGlowRegion dgr && (dgr.blending != Blending.additive || Math.abs(dgr.layer - Layer.blockAdditive) > 0.0001f)) return false;
        }
        return true;
    }

    public boolean tryDrawInstanced(Building build){
        if(build == null || build.block == null || build.block.minfo.mod != null || renderer == null){
            return false;
        }
        if(!renderer.instanced.isBlockLayerActive(Layer.block) || !canUseBlockLayerInstancing()){
            return false;
        }

        int baseSlots = 0, overlaySlots = 0, baseAddSlots = 0, addSlots = 0;
        boolean afterPlasma = false;
        for(var d : drawers){
            if(d instanceof DrawDefault){
                if(build.block.region == null || build.block.region.texture == null) return false;
                if(afterPlasma) overlaySlots += 1; else baseSlots += 1;
            }else if(d instanceof DrawRegion dr){
                if(dr.layer > 0f || dr.region == null || dr.region.texture == null) return false;
                int s = dr.spinSprite ? 2 : 1;
                if(afterPlasma) overlaySlots += s; else baseSlots += s;
            }else if(d instanceof DrawPower dp){
                if(dp.layer > 0f || build.power == null) return false;
                int s;
                if(dp.mixcol){
                    if(dp.emptyRegion != null && dp.emptyRegion.found()){
                        if(dp.emptyRegion.texture == null) return false;
                        s = 1;
                    }else if(Core.atlas != null && Core.atlas.white() != null && Core.atlas.white().texture != null){
                        s = 1;
                    }else{
                        return false;
                    }
                }else{
                    if(dp.emptyRegion == null || dp.emptyRegion.texture == null
                        || dp.fullRegion == null || dp.fullRegion.texture == null){
                        return false;
                    }
                    s = 2;
                }
                if(afterPlasma) overlaySlots += s; else baseSlots += s;
            }else if(d instanceof DrawLiquidTile dlt){
                if(afterPlasma || build.liquids == null) return false;
                Liquid drawn = dlt.drawLiquid != null ? dlt.drawLiquid : build.liquids.current();
                float alpha = drawn != null ? build.liquids.get(drawn) / build.block.liquidCapacity * dlt.alpha : 0f;
                if(alpha >= 1f / 255f){
                    if(renderer.fluidFrames == null) return false;
                    TextureRegion fReg = renderer.fluidFrames[drawn.gas ? 1 : 0][drawn.getAnimationFrame()];
                    if(fReg == null || fReg.texture == null) return false;
                    baseSlots += build.block.size * build.block.size;
                }
            }else if(d instanceof DrawPumpLiquid dpl){
                if(build instanceof PumpBuild pump && pump.liquidDrop != null && build.liquids != null){
                    float alpha = build.liquids.get(pump.liquidDrop) / build.block.liquidCapacity;
                    if(alpha >= 1f / 255f){
                        if(dpl.liquid == null || dpl.liquid.texture == null) return false;
                        if(afterPlasma) overlaySlots += 1; else baseSlots += 1;
                    }
                }
            }else if(d instanceof DrawLiquidRegion dlr){
                if(build.liquids == null) return false;
                Liquid drawn = dlr.drawLiquid != null ? dlr.drawLiquid : build.liquids.current();
                float alpha = drawn != null ? build.liquids.get(drawn) / build.block.liquidCapacity * dlr.alpha : 0f;
                if(alpha >= 1f / 255f){
                    if(dlr.liquid == null || dlr.liquid.texture == null) return false;
                    if(afterPlasma) overlaySlots += 1; else baseSlots += 1;
                }
            }else if(d instanceof DrawBlurSpin dbs){
                TextureRegion reg = build.warmup() > dbs.blurThresh ? dbs.blurRegion : dbs.region;
                if(reg == null || reg.texture == null) return false;
                if(afterPlasma) overlaySlots += 2; else baseSlots += 2;
            }else if(d instanceof DrawWarmupRegion dwr){
                float warmup = build.warmup();
                if(warmup > 0.001f){
                    if(dwr.region == null || dwr.region.texture == null) return false;
                    if(afterPlasma) overlaySlots += 1; else baseSlots += 1;
                }
            }else if(d instanceof DrawGlowRegion dgr){
                if(build.warmup() > 0.001f){
                    if(dgr.region == null || dgr.region.texture == null) return false;
                    addSlots += 1;
                }
            }else if(d instanceof DrawPlasma dp){
                afterPlasma = true;
                if(build.warmup() > 0.001f){
                    if(dp.regions == null) return false;
                    for(int i = 0; i < dp.regions.length; i++){
                        if(dp.regions[i] == null || dp.regions[i].texture == null) return false;
                    }
                    baseAddSlots += dp.regions.length;
                }
            }else{
                return false;
            }
        }

        if(!renderer.instanced.canAcceptBlockBase(baseSlots)) return false;
        if(overlaySlots > 0 && !renderer.instanced.canAcceptBlockOverlays(overlaySlots)) return false;
        if(baseAddSlots > 0 && !renderer.instanced.canAcceptBlockBaseAdditive(baseAddSlots)) return false;
        if(addSlots > 0 && !renderer.instanced.canAcceptBlockAdditive(addSlots)) return false;

        afterPlasma = false;
        for(var d : drawers){
            if(d instanceof DrawDefault){
                if(afterPlasma){
                    renderer.instanced.addBlockOverlay(build.block.region, build.x, build.y, build.drawrot(), 1f, 1f, 1f, 1f);
                }else{
                    renderer.instanced.addBlockBase(build.block.region, build.x, build.y, build.drawrot());
                }
            }else if(d instanceof DrawRegion dr){
                float rot = build.totalProgress() * dr.rotateSpeed + dr.rotation + (dr.buildingRotate ? build.rotdeg() : 0f);
                float r = dr.color != null ? dr.color.r : 1f;
                float g = dr.color != null ? dr.color.g : 1f;
                float b = dr.color != null ? dr.color.b : 1f;
                float a = dr.color != null ? dr.color.a : 1f;
                if(afterPlasma){
                    if(dr.spinSprite){
                        renderer.instanced.addBlockOverlaySpin(dr.region, build.x + dr.x, build.y + dr.y, rot, r, g, b, a);
                    }else{
                        renderer.instanced.addBlockOverlay(dr.region, build.x + dr.x, build.y + dr.y, rot, r, g, b, a);
                    }
                }else{
                    if(dr.spinSprite){
                        renderer.instanced.addBlockBaseSpin(dr.region, build.x + dr.x, build.y + dr.y, rot, r, g, b, a);
                    }else{
                        renderer.instanced.addBlockBase(dr.region, build.x + dr.x, build.y + dr.y, rot, r, g, b, a);
                    }
                }
            }else if(d instanceof DrawPower dp){
                if(dp.mixcol){
                    Color c = Tmp.c1.set(dp.emptyLightColor).lerp(dp.fullLightColor, build.power.status);
                    if(dp.emptyRegion != null && dp.emptyRegion.found()){
                        if(afterPlasma){
                            renderer.instanced.addBlockOverlay(dp.emptyRegion, build.x, build.y, 0f, c.r, c.g, c.b, c.a);
                        }else{
                            renderer.instanced.addBlockBase(dp.emptyRegion, build.x, build.y, 0f, c.r, c.g, c.b, c.a);
                        }
                    }else{
                        float side = (tilesize * build.block.size / 2f - 1f) * 2f;
                        if(afterPlasma){
                            renderer.instanced.addBlockOverlayRect(Core.atlas.white(), build.x, build.y, side, side, 0f, c.r, c.g, c.b, c.a);
                        }else{
                            renderer.instanced.addBlockBaseRect(Core.atlas.white(), build.x, build.y, side, side, 0f, c.r, c.g, c.b, c.a);
                        }
                    }
                }else{
                    if(afterPlasma){
                        renderer.instanced.addBlockOverlay(dp.emptyRegion, build.x, build.y, 0f, 1f, 1f, 1f, 1f);
                        renderer.instanced.addBlockOverlay(dp.fullRegion, build.x, build.y, 0f, 1f, 1f, 1f, Mathf.clamp(build.power.status));
                    }else{
                        renderer.instanced.addBlockBase(dp.emptyRegion, build.x, build.y);
                        renderer.instanced.addBlockBase(dp.fullRegion, build.x, build.y, 0f, 1f, 1f, 1f, Mathf.clamp(build.power.status));
                    }
                }
            }else if(d instanceof DrawLiquidTile dlt){
                Liquid drawn = dlt.drawLiquid != null ? dlt.drawLiquid : build.liquids.current();
                float alpha = drawn != null ? build.liquids.get(drawn) / build.block.liquidCapacity * dlt.alpha : 0f;
                if(alpha >= 1f / 255f){
                    LiquidBlock.drawTiledFramesInstanced(build.block.size, build.x, build.y, dlt.padLeft, dlt.padRight, dlt.padTop, dlt.padBottom, drawn, alpha);
                }
            }else if(d instanceof DrawPumpLiquid dpl){
                if(build instanceof PumpBuild pump && pump.liquidDrop != null){
                    float alpha = build.liquids.get(pump.liquidDrop) / build.block.liquidCapacity;
                    if(alpha >= 1f / 255f){
                        Color c = pump.liquidDrop.color;
                        if(afterPlasma){
                            renderer.instanced.addBlockOverlay(dpl.liquid, build.x, build.y, 0f, c.r, c.g, c.b, alpha * c.a);
                        }else{
                            renderer.instanced.addBlockBase(dpl.liquid, build.x, build.y, 0f, c.r, c.g, c.b, alpha * c.a);
                        }
                    }
                }
            }else if(d instanceof DrawLiquidRegion dlr){
                Liquid drawn = dlr.drawLiquid != null ? dlr.drawLiquid : build.liquids.current();
                float alpha = drawn != null ? build.liquids.get(drawn) / build.block.liquidCapacity * dlr.alpha : 0f;
                if(alpha >= 1f / 255f){
                    Color c = drawn.color;
                    if(afterPlasma){
                        renderer.instanced.addBlockOverlay(dlr.liquid, build.x, build.y, 0f, c.r, c.g, c.b, alpha * c.a);
                    }else{
                        renderer.instanced.addBlockBase(dlr.liquid, build.x, build.y, 0f, c.r, c.g, c.b, alpha * c.a);
                    }
                }
            }else if(d instanceof DrawBlurSpin dbs){
                TextureRegion reg = build.warmup() > dbs.blurThresh ? dbs.blurRegion : dbs.region;
                float rot = build.totalProgress() * dbs.rotateSpeed;
                if(afterPlasma){
                    renderer.instanced.addBlockOverlaySpin(reg, build.x + dbs.x, build.y + dbs.y, rot, 1f, 1f, 1f, 1f);
                }else{
                    renderer.instanced.addBlockBaseSpin(reg, build.x + dbs.x, build.y + dbs.y, rot, 1f, 1f, 1f, 1f);
                }
            }else if(d instanceof DrawWarmupRegion dwr){
                float warmup = build.warmup();
                if(warmup > 0.001f){
                    float a = warmup * (1f - dwr.sinMag) + Mathf.absin(Time.time, dwr.sinScl, dwr.sinMag) * warmup;
                    if(a >= 1f / 255f){
                        Color c = dwr.color;
                        if(afterPlasma){
                            renderer.instanced.addBlockOverlay(dwr.region, build.x, build.y, 0f, c.r, c.g, c.b, a);
                        }else{
                            renderer.instanced.addBlockBase(dwr.region, build.x, build.y, 0f, c.r, c.g, c.b, a);
                        }
                    }
                }
            }else if(d instanceof DrawGlowRegion dgr){
                float warmup = build.warmup();
                if(warmup > 0.001f){
                    float a = (Mathf.absin(build.totalProgress(), dgr.glowScale, dgr.alpha) * dgr.glowIntensity + 1f - dgr.glowIntensity) * warmup * dgr.alpha;
                    if(a >= 1f / 255f){
                        float rot = build.totalProgress() * dgr.rotateSpeed + (dgr.rotate ? build.rotdeg() : 0f);
                        Color c = dgr.color;
                        renderer.instanced.addBlockAdditive(dgr.region, build.x, build.y, rot, c.r, c.g, c.b, a);
                    }
                }
            }else if(d instanceof DrawPlasma dp){
                afterPlasma = true;
                float warmup = build.warmup();
                if(warmup > 0.001f){
                    int len = dp.regions.length;
                    for(int i = 0; i < len; i++){
                        TextureRegion preg = dp.regions[i];
                        float r = (float)preg.width * preg.scl() - 3f + Mathf.absin(Time.time, 2f + i * 1f, 5f - i * 0.5f);
                        Color c = Tmp.c1.set(dp.plasma1).lerp(dp.plasma2, (float)i / len);
                        float a = (0.3f + Mathf.absin(Time.time, 2f + i * 2f, 0.3f + i * 0.05f)) * warmup;
                        renderer.instanced.addBlockBaseAdditiveRect(preg, build.x + dp.x, build.y + dp.y, r, r, build.totalProgress() * (12f + i * 6f), c.r, c.g, c.b, a);
                    }
                }
            }
        }
        return true;
    }
}
