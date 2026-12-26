package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.Texture.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.meta.*;

import static mindustry.Vars.*;

public final class FogRenderer{
    private FrameBuffer staticFog = new FrameBuffer(), dynamicFog = new FrameBuffer(), staticBuildingsFog = new FrameBuffer();
    private LongSeq events = new LongSeq();
    private final Seq<Building> dynamicFogBuildings = new Seq<>(false, 32, Building.class);
    private Rect rect = new Rect();
    private @Nullable Team lastTeam;
    private @Nullable Team lastDynamicTeam;
    private boolean staticBuildingsDirty = true;
    private long lastDynamicUpdateId = -1L;

    public FogRenderer(){
        Events.on(WorldLoadEvent.class, event -> {
            lastTeam = null;
            lastDynamicTeam = null;
            lastDynamicUpdateId = -1L;
            staticBuildingsDirty = true;
            dynamicFogBuildings.clear();
            events.clear();
        });
        Events.on(TileChangeEvent.class, event -> {
            if(event.tile != null && (event.tile.block().fogRadius > 0 || event.tile.build != null)){
                staticBuildingsDirty = true;
            }
        });
        Events.on(TilePreChangeEvent.class, event -> {
            if(event.tile != null && event.tile.block().fogRadius > 0){
                staticBuildingsDirty = true;
            }
        });
        Events.on(BuildTeamChangeEvent.class, event -> staticBuildingsDirty = true);
        Events.on(BlockBuildEndEvent.class, event -> staticBuildingsDirty = true);
        Events.on(BlockDestroyEvent.class, event -> staticBuildingsDirty = true);
    }

    public void handleEvent(long event){
        events.add(event);
    }

    public Texture getStaticTexture(){
        return staticFog.getTexture();
    }

    public Texture getDynamicTexture(){
        return dynamicFog.getTexture();
    }

    private void rebuildStaticBuildingsFog(Team team){
        dynamicFogBuildings.clear();
        staticBuildingsFog.resize(world.width(), world.height());
        float wf = staticFog.getWidth() * tilesize;
        float hf = staticFog.getHeight() * tilesize;

        Draw.proj(0, 0, wf, hf);
        staticBuildingsFog.begin(Color.black);
        ScissorStack.push(rect.set(1, 1, staticFog.getWidth() - 2, staticFog.getHeight() - 2));
        Draw.color(Color.white);

        for(var build : indexer.getFlagged(team, BlockFlag.hasFogRadius)){
            // Radars (efficiency-scaled) and Turrets (ammo range bonus) have dynamic fogRadius()
            if(build instanceof Radar.RadarBuild || build instanceof Turret.TurretBuild){
                dynamicFogBuildings.add(build);
            }else{
                poly(build.x, build.y, build.fogRadius() * tilesize);
            }
        }

        staticBuildingsFog.end();
        ScissorStack.pop();
        Draw.proj(Core.camera);
        staticBuildingsDirty = false;
    }

    public void drawFog(){
        //there is no fog.
        if(fogControl.getDiscovered(player.team()) == null) return;

        //resize if world size changes
        boolean clearStatic = staticFog.resizeCheck(world.width(), world.height());
        boolean dynamicResized = dynamicFog.resizeCheck(world.width(), world.height());
        boolean staticBuildResized = staticBuildingsFog.resizeCheck(world.width(), world.height());

        Team team = player.team();
        if(state.rules.staticFog && team != lastTeam){
            copyFromCpu();
            lastTeam = team;
            clearStatic = false;
        }

        boolean teamChanged = team != lastDynamicTeam;
        if(staticBuildingsDirty || staticBuildResized || teamChanged){
            rebuildStaticBuildingsFog(team);
            lastDynamicTeam = team;
            lastDynamicUpdateId = -1L;
        }

        // Re-render dynamic fog only when simulation tick advances, FBO resized, or buildings/team changed
        long curUpdateId = state.updateId;
        if(curUpdateId != lastDynamicUpdateId || dynamicResized){
            lastDynamicUpdateId = curUpdateId;
            float wf = staticFog.getWidth() * tilesize;
            float hf = staticFog.getHeight() * tilesize;

            Draw.proj(0, 0, wf, hf);
            dynamicFog.begin(Color.black);
            ScissorStack.push(rect.set(1, 1, staticFog.getWidth() - 2, staticFog.getHeight() - 2));

            // 1-quad blit of cached static building fog
            Texture staticBuildTex = staticBuildingsFog.getTexture();
            staticBuildTex.setFilter(TextureFilter.nearest);
            Tmp.tr1.set(staticBuildTex);
            Tmp.tr1.set(0f, 1f, 1f, 0f);
            Draw.color(Color.white);
            Draw.rect(Tmp.tr1, wf * 0.5f, hf * 0.5f, wf, hf);

            // Overlay dynamic fog-radius buildings (radars, ammo-boosted turrets)
            Building[] dynBuilds = dynamicFogBuildings.items;
            for(int i = 0, n = dynamicFogBuildings.size; i < n; i++){
                Building build = dynBuilds[i];
                if(build != null && build.isValid() && build.team == team){
                    float r = build.fogRadius();
                    if(r > 0.01f) poly(build.x, build.y, r * tilesize);
                }
            }

            // Overlay moving ally units (team.data().units is an untyped Seq<Unit>, so iterate via get(i))
            var units = team.data().units;
            for(int i = 0, n = units.size; i < n; i++){
                Unit unit = units.get(i);
                poly(unit.x, unit.y, unit.type.fogRadius * tilesize);
            }

            dynamicFog.end();
            ScissorStack.pop();
            Draw.proj(Core.camera);
        }

        //grab static events
        if(state.rules.staticFog && (clearStatic || events.size > 0)){
            //set projection to whole map
            Draw.proj(0, 0, staticFog.getWidth(), staticFog.getHeight());

            //if the buffer resized, it contains garbage now, clearStatic it.
            if(clearStatic){
                staticFog.begin(Color.black);
            }else{
                staticFog.begin();
            }

            ScissorStack.push(rect.set(1, 1, staticFog.getWidth() - 2, staticFog.getHeight() - 2));

            Draw.color(Color.white);

            //process new static fog events
            for(int i = 0; i < events.size; i++){
                renderEvent(events.items[i]);
            }
            events.clear();

            staticFog.end();
            ScissorStack.pop();
            Draw.proj(Core.camera);
        }

        if(state.rules.staticFog){
            staticFog.getTexture().setFilter(TextureFilter.linear);
        }
        dynamicFog.getTexture().setFilter(TextureFilter.linear);

        Draw.shader(Shaders.fog);
        Draw.color(state.rules.dynamicColor, Float.isNaN(state.rules.dynamicColor.a) ? 0.5f : Math.max(0.5f, state.rules.dynamicColor.a));
        Draw.fbo(dynamicFog.getTexture(), world.width(), world.height(), tilesize);
        //TODO ai check?
        if(state.rules.staticFog){
            //TODO why does this require a half-tile offset while dynamic does not
            Draw.color(state.rules.staticColor, 1f);
            Draw.fbo(staticFog.getTexture(), world.width(), world.height(), tilesize, tilesize/2f);
        }
        Draw.shader();
    }

    void poly(float x, float y, float rad){
        Fill.poly(x, y, 20, rad);
    }

    void renderEvent(long e){
        Tile tile = world.tile(FogEvent.x(e), FogEvent.y(e));
        float o = 0f;
        //visual offset for uneven blocks; this is not reflected on the CPU, but it doesn't really matter
        if(tile != null && tile.block().size % 2 == 0 && tile.isCenter()){
            o = 0.5f;
        }
        Fill.poly(FogEvent.x(e) + 0.5f + o, FogEvent.y(e) + 0.5f + o, 20, FogEvent.radius(e) + 0.3f);
    }

    public void copyFromCpu(){
        staticFog.resize(world.width(), world.height());
        staticFog.begin(Color.black);
        Draw.proj(0, 0, staticFog.getWidth(), staticFog.getHeight());
        Draw.color();
        int ww = world.width(), wh = world.height();

        var data = fogControl.getDiscovered(player.team());
        int len = world.width() * world.height();
        if(data != null){
            for(int i = 0; i < len; i++){
                if(data.get(i)){
                    //TODO slow, could do scanlines instead at the very least.
                    int x = i % ww, y = i / ww;

                    //manually clip with 1 pixel of padding so the borders are never fully revealed
                    if(x > 0 && y > 0 && x < ww - 1 && y < wh - 1){
                        Fill.rect(x + 0.5f, y + 0.5f, 1f, 1f);
                    }
                }
            }
        }

        staticFog.end();
        Draw.proj(Core.camera);
    }

}
