package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;

import static mindustry.Vars.*;

/** Renders overlay lights. Client only. */
public class LightRenderer implements Disposable{
    private static final float CULL_PAD = 16f;

    private float[] vertices = new float[24];
    private FrameBuffer buffer = new FrameBuffer();
    private @Nullable InstancedSpriteBucket circleBucket;
    private Seq<Runnable> lights = new Seq<>(Runnable.class);
    private Seq<CircleLight> circles = new Seq<>(CircleLight.class);
    private Seq<RegionLight> regions = new Seq<>(RegionLight.class);
    private Seq<LineLight> lines = new Seq<>(LineLight.class);
    private int circleIndex = 0;
    private int regionIndex = 0;
    private int lineIndex = 0;
    private TextureRegion circleRegion, circleEndRegion, circleMidRegion;

    private static boolean isVisible(float x, float y, float radius){
        if(Core.camera == null) return true;
        float hw = Core.camera.width * 0.5f + radius + CULL_PAD;
        float hh = Core.camera.height * 0.5f + radius + CULL_PAD;
        return Math.abs(x - Core.camera.position.x) <= hw
            && Math.abs(y - Core.camera.position.y) <= hh;
    }

    private static boolean isLineVisible(float x, float y, float x2, float y2, float pad){
        if(Core.camera == null) return true;
        float hw = Core.camera.width * 0.5f + pad + CULL_PAD;
        float hh = Core.camera.height * 0.5f + pad + CULL_PAD;
        float cx = Core.camera.position.x, cy = Core.camera.position.y;
        return Math.max(x, x2) >= cx - hw && Math.min(x, x2) <= cx + hw
            && Math.max(y, y2) >= cy - hh && Math.min(y, y2) <= cy + hh;
    }

    public void add(Runnable run){
        if(!enabled()) return;

        lights.add(run);
    }

    public void add(float x, float y, float radius, Color color, float opacity){
        if(!enabled() || radius <= 0f || !isVisible(x, y, radius)) return;

        float res = Color.toFloatBits(color.r, color.g, color.b, opacity);
        int rgba = InstancedSpriteBucket.packRgba(color.r, color.g, color.b, opacity);

        if(circles.size <= circleIndex) circles.add(new CircleLight());

        //pool circles to prevent runaway GC usage from lambda capturing
        var light = circles.items[circleIndex];
        light.set(x, y, res, rgba, radius);

        circleIndex ++;
    }
    
    public void add(float x, float y, TextureRegion region, Color color, float opacity){
        add(x, y, region, 0f, color, opacity);
    }

    public void add(float x, float y, TextureRegion region, float rotation, Color color, float opacity){
        if(!enabled() || region == null) return;

        float xscl = Draw.xscl, yscl = Draw.yscl;
        float radius = Math.max(region.width * Math.abs(xscl), region.height * Math.abs(yscl)) * region.scl() * 0.75f;
        if(!isVisible(x, y, radius)) return;

        if(regions.size <= regionIndex) regions.add(new RegionLight());
        regions.items[regionIndex++].set(x, y, region, rotation, color.toFloatBits(), opacity, xscl, yscl);
    }

    public void line(float x, float y, float x2, float y2, float stroke, Color tint, float alpha){
        if(!enabled() || !isLineVisible(x, y, x2, y2, stroke)) return;

        if(lines.size <= lineIndex) lines.add(new LineLight());
        lines.items[lineIndex++].set(x, y, x2, y2, stroke, Color.toFloatBits(tint.r, tint.g, tint.b, alpha));
    }

    private void drawLineLight(LineLight l, TextureRegion ledge, TextureRegion lmid){
        float x = l.x, y = l.y, x2 = l.x2, y2 = l.y2, stroke = l.stroke;
        float color = l.color;
        float rot = Mathf.angleExact(x2 - x, y2 - y);

        float u = lmid.u;
        float v = lmid.v2;
        float u2 = lmid.u2;
        float v2 = lmid.v;

        Vec2 v1 = Tmp.v1.trnsExact(rot + 90f, stroke);
        float lx1 = x - v1.x, ly1 = y - v1.y,
        lx2 = x + v1.x, ly2 = y + v1.y,
        lx3 = x2 + v1.x, ly3 = y2 + v1.y,
        lx4 = x2 - v1.x, ly4 = y2 - v1.y;

        vertices[0] = lx1;
        vertices[1] = ly1;
        vertices[2] = color;
        vertices[3] = u;
        vertices[4] = v;
        vertices[5] = 0;

        vertices[6] = lx2;
        vertices[7] = ly2;
        vertices[8] = color;
        vertices[9] = u;
        vertices[10] = v2;
        vertices[11] = 0;

        vertices[12] = lx3;
        vertices[13] = ly3;
        vertices[14] = color;
        vertices[15] = u2;
        vertices[16] = v2;
        vertices[17] = 0;

        vertices[18] = lx4;
        vertices[19] = ly4;
        vertices[20] = color;
        vertices[21] = u2;
        vertices[22] = v;
        vertices[23] = 0;

        Draw.vert(ledge.texture, vertices, 0, vertices.length);

        Vec2 v3 = Tmp.v2.trnsExact(rot, stroke);

        u = ledge.u;
        v = ledge.v2;
        u2 = ledge.u2;
        v2 = ledge.v;

        vertices[0] = lx4;
        vertices[1] = ly4;
        vertices[2] = color;
        vertices[3] = u;
        vertices[4] = v;
        vertices[5] = 0;

        vertices[6] = lx3;
        vertices[7] = ly3;
        vertices[8] = color;
        vertices[9] = u;
        vertices[10] = v2;
        vertices[11] = 0;

        vertices[12] = lx3 + v3.x;
        vertices[13] = ly3 + v3.y;
        vertices[14] = color;
        vertices[15] = u2;
        vertices[16] = v2;
        vertices[17] = 0;

        vertices[18] = lx4 + v3.x;
        vertices[19] = ly4 + v3.y;
        vertices[20] = color;
        vertices[21] = u2;
        vertices[22] = v;
        vertices[23] = 0;

        Draw.vert(ledge.texture, vertices, 0, vertices.length);

        vertices[0] = lx2;
        vertices[1] = ly2;
        vertices[2] = color;
        vertices[3] = u;
        vertices[4] = v;
        vertices[5] = 0;

        vertices[6] = lx1;
        vertices[7] = ly1;
        vertices[8] = color;
        vertices[9] = u;
        vertices[10] = v2;
        vertices[11] = 0;

        vertices[12] = lx1 - v3.x;
        vertices[13] = ly1 - v3.y;
        vertices[14] = color;
        vertices[15] = u2;
        vertices[16] = v2;
        vertices[17] = 0;

        vertices[18] = lx2 - v3.x;
        vertices[19] = ly2 - v3.y;
        vertices[20] = color;
        vertices[21] = u2;
        vertices[22] = v;
        vertices[23] = 0;

        Draw.vert(ledge.texture, vertices, 0, vertices.length);
    }

    public boolean enabled(){
        return state.rules.lighting && state.rules.ambientLight.a > 0.0001f && renderer.drawLight;
    }

    public void draw(){
        if(!Vars.enableLight){
            lights.clear();
            circleIndex = 0;
            for(int i = 0; i < regionIndex; i++) regions.items[i].region = null;
            regionIndex = 0;
            lineIndex = 0;
            return;
        }

        if(circleRegion == null){
            circleRegion = Core.atlas.find("circle-shadow");
            circleEndRegion = Core.atlas.find("circle-end");
            circleMidRegion = Core.atlas.find("circle-mid");
        }

        int div = ForkQoL.lightResolutionDivisor();
        buffer.resize(Math.max(4, Core.graphics.getWidth() / div), Math.max(4, Core.graphics.getHeight() / div));

        Draw.color();
        buffer.begin(Color.clear);
        Draw.sort(false);
        Gl.blendEquationSeparate(Gl.funcAdd, Gl.max);
        //apparently necessary
        Blending.normal.apply();

        for(int i = 0, n = lights.size; i < n; i++){
            lights.items[i].run();
        }
        for(int i = 0; i < regionIndex; i++){
            var reg = regions.items[i];
            Draw.color(reg.color);
            Draw.alpha(reg.opacity);
            Draw.scl(reg.xscl, reg.yscl);
            Draw.rect(reg.region, reg.x, reg.y, reg.rotation);
            reg.region = null;
        }
        Draw.scl();
        if(lineIndex > 0 && circleEndRegion != null && circleMidRegion != null){
            for(int i = 0; i < lineIndex; i++){
                drawLineLight(lines.items[i], circleEndRegion, circleMidRegion);
            }
        }
        if(circleIndex > 0){
            if(circleRegion != null && circleRegion.texture != null
                && renderer != null && renderer.instanced != null && renderer.instanced.canFlushImmediate()){
                if(circleBucket == null){
                    circleBucket = new InstancedSpriteBucket(1024, InstancedSpriteBucket.maxInstances);
                }
                circleBucket.clear();
                for(int i = 0; i < circleIndex; i++){
                    var cir = circles.items[i];
                    float diameter = cir.radius * 2f;
                    if(!circleBucket.tryAddPackedRgba(circleRegion, cir.x, cir.y, diameter, diameter, 0f, cir.rgba)){
                        renderer.instanced.flushImmediateBucket(circleBucket);
                        if(!circleBucket.tryAddPackedRgba(circleRegion, cir.x, cir.y, diameter, diameter, 0f, cir.rgba)){
                            Draw.color(cir.color);
                            Draw.rect(circleRegion, cir.x, cir.y, diameter, diameter);
                        }
                    }
                }
                renderer.instanced.flushImmediateBucket(circleBucket);
            }else{
                for(int i = 0; i < circleIndex; i++){
                    var cir = circles.items[i];
                    Draw.color(cir.color);
                    Draw.rect(circleRegion, cir.x, cir.y, cir.radius * 2, cir.radius * 2);
                }
            }
        }
        Draw.reset();
        Draw.sort(true);
        buffer.end();
        Gl.blendEquationSeparate(Gl.funcAdd, Gl.funcAdd);

        Draw.color();
        Shaders.light.ambient.set(state.rules.ambientLight);
        buffer.blit(Shaders.light);

        lights.clear();
        circleIndex = 0;
        regionIndex = 0;
        lineIndex = 0;
    }

    @Override
    public void dispose(){
        if(circleBucket != null){
            circleBucket.dispose();
            circleBucket = null;
        }
        if(buffer != null){
            buffer.dispose();
        }
    }

    static class CircleLight{
        float x, y, color, radius;
        int rgba;

        public void set(float x, float y, float color, int rgba, float radius){
            this.x = x;
            this.y = y;
            this.color = color;
            this.rgba = rgba;
            this.radius = radius;
        }
    }

    static class RegionLight{
        float x, y, rotation, color, opacity, xscl, yscl;
        TextureRegion region;

        public void set(float x, float y, TextureRegion region, float rotation, float color, float opacity, float xscl, float yscl){
            this.x = x;
            this.y = y;
            this.region = region;
            this.rotation = rotation;
            this.color = color;
            this.opacity = opacity;
            this.xscl = xscl;
            this.yscl = yscl;
        }
    }

    static class LineLight{
        float x, y, x2, y2, stroke, color;

        public void set(float x, float y, float x2, float y2, float stroke, float color){
            this.x = x;
            this.y = y;
            this.x2 = x2;
            this.y2 = y2;
            this.stroke = stroke;
            this.color = color;
        }
    }
}
