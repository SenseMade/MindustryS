package mindustry.world.blocks.liquid;

import arc.graphics.g2d.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;

import static mindustry.Vars.*;

public class LiquidRouter extends LiquidBlock{
    public float liquidPadding = 0f;

    public LiquidRouter(String name){
        super(name);
        solid = true;
        noUpdateDisabled = true;
        canOverdrive = false;
        floating = true;
    }

    @Override
    public TextureRegion[] icons(){
        return new TextureRegion[]{bottomRegion, region};
    }

    public class LiquidRouterBuild extends LiquidBuild{
        @Override
        public void updateTile(){
            dumpLiquid(liquids.current());
        }

        @Override
        public void draw(){
            if(getClass() == LiquidRouterBuild.class && minfo.mod == null && renderer != null && renderer.instanced.isBlockLayerActive(Layer.block)){
                boolean drawLiquid = liquids.currentAmount() > 0.001f;
                Liquid cur = drawLiquid ? liquids.current() : null;
                int slots = 2 + (drawLiquid ? size * size : 0);
                TextureRegion liqRegion = drawLiquid && cur != null && renderer.fluidFrames != null
                    ? renderer.fluidFrames[cur.gas ? 1 : 0][cur.getAnimationFrame()] : null;

                if(bottomRegion != null && bottomRegion.texture != null
                    && region != null && region.texture != null
                    && (!drawLiquid || (liqRegion != null && liqRegion.texture != null))
                    && renderer.instanced.canAcceptBlockBase(slots)){
                    renderer.instanced.addBlockBase(bottomRegion, x, y);
                    if(drawLiquid){
                        drawTiledFramesInstanced(size, x, y, liquidPadding, liquidPadding, liquidPadding, liquidPadding, cur, liquids.currentAmount() / liquidCapacity);
                    }
                    renderer.instanced.addBlockBase(region, x, y);
                    return;
                }
            }

            Draw.rect(bottomRegion, x, y);

            if(liquids.currentAmount() > 0.001f){
                drawTiledFrames(size, x, y, liquidPadding, liquids.current(), liquids.currentAmount() / liquidCapacity);
            }

            Draw.rect(region, x, y);
        }

        @Override
        public boolean acceptLiquid(Building source, Liquid liquid){
            return (liquids.current() == liquid || liquids.currentAmount() < 0.2f);
        }
    }
}
