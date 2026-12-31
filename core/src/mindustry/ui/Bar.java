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
import arc.util.*;
import arc.util.pooling.*;
import mindustry.gen.*;

public class Bar extends Element{
    private static Rect scissor = new Rect();

    private Floatp fraction;
    private CharSequence name = "";
    private @Nullable Prov<TextureRegion> icon;
    private float value, lastValue, blink, outlineRadius, fontScale = 1f;
    private boolean frozen;
    private Color blinkColor = new Color(), outlineColor = new Color();

    public Bar(String name, Color color, Floatp fraction){
        this.fraction = fraction;
        this.name = Core.bundle.get(name, name);
        this.blinkColor.set(color);
        lastValue = value = fraction.get();
        setColor(color);
    }

    public Bar(Prov<CharSequence> name, Prov<Color> color, Floatp fraction){
        this.fraction = fraction;
        lastValue = value = Mathf.clamp(fraction.get());
        update(() -> {
            this.name = name.get();
            this.blinkColor.set(color.get());
            setColor(color.get());
        });
    }

    public Bar(){

    }

    public void reset(float value){
        this.value = lastValue = blink = value;
    }

    public void set(Prov<String> name, Floatp fraction, Color color){
        this.fraction = fraction;
        this.lastValue = fraction.get();
        this.blinkColor.set(color);
        setColor(color);
        update(() -> this.name = name.get());
    }

    public void snap(){
        if(fraction == null) return;
        lastValue = value = Mathf.clamp(fraction.get());
        blink = 0f;
    }

    public Bar outline(Color color, float stroke){
        outlineColor.set(color);
        outlineRadius = Scl.scl(stroke);
        return this;
    }

    public void flash(){
        blink = 1f;
    }

    public void freeze(){
        frozen = true;
        blink = 0f;
    }

    public void unfreeze(){
        frozen = false;
    }

    public boolean isFrozen(){
        return frozen;
    }

    public Bar blink(Color color){
        blinkColor.set(color);
        return this;
    }

    public Bar icon(Prov<TextureRegion> icon){
        this.icon = icon;
        return this;
    }

    public Bar fontScale(float scale){
        this.fontScale = scale;
        return this;
    }

    static float patchMinHeight(Drawable drawable){
        if(drawable instanceof NinePatchDrawable npd && npd.getPatch() != null){
            return npd.getPatch().getTopHeight() + npd.getPatch().getBottomHeight();
        }
        return 0f;
    }

    static float patchMinWidth(Drawable drawable){
        if(drawable instanceof NinePatchDrawable npd && npd.getPatch() != null){
            return npd.getPatch().getLeftWidth() + npd.getPatch().getRightWidth();
        }
        return 0f;
    }

    public static float computePatchScale(float height, float minPatchHeight){
        return (minPatchHeight > 0f && height > 0f && height < minPatchHeight) ? height / minPatchHeight : 1f;
    }

    private static void drawBarPatch(Drawable drawable, float x, float y, float width, float height, float scale){
        if(scale < 1f && drawable instanceof NinePatchDrawable npd){
            npd.draw(x, y, 0f, 0f, width / scale, height / scale, scale, scale, 0f);
        }else{
            drawable.draw(x, y, width, height);
        }
    }

    @Override
    public void draw(){
        if(fraction == null) return;

        if(!frozen){
            float computed = Mathf.clamp(fraction.get());


            if(lastValue > computed){
                blink = 1f;
                lastValue = computed;
            }

            if(Float.isNaN(lastValue)) lastValue = 0;
            if(Float.isInfinite(lastValue)) lastValue = 1f;
            if(Float.isNaN(value)) value = 0;
            if(Float.isInfinite(value)) value = 1f;
            if(Float.isNaN(computed)) computed = 0;
            if(Float.isInfinite(computed)) computed = 1f;

            blink = Mathf.lerpDelta(blink, 0f, 0.2f);
            value = Mathf.lerpDelta(value, computed, 0.15f);
        }

        Drawable bar = Tex.bar;
        Drawable top = Tex.barTop;
        float minPatchHeight = Math.max(patchMinHeight(bar), patchMinHeight(top));
        float patchScale = computePatchScale(height, minPatchHeight);

        if(outlineRadius > 0){
            Draw.color(outlineColor);
            float outlineH = height + outlineRadius * 2f;
            float outlineScale = computePatchScale(outlineH, minPatchHeight);
            drawBarPatch(bar, x - outlineRadius, y - outlineRadius, width + outlineRadius * 2f, outlineH, outlineScale);
        }

        Draw.colorl(0.1f);
        Draw.alpha(parentAlpha);
        drawBarPatch(bar, x, y, width, height, patchScale);
        Draw.color(color, blinkColor, blink);
        Draw.alpha(parentAlpha);

        float topWidth = width * value;
        float minTopW = Math.max(patchMinWidth(top), Core.atlas.find("bar-top").width) * patchScale;

        if(topWidth > minTopW){
            drawBarPatch(top, x, y, topWidth, height, patchScale);
        }else if(topWidth > 0f){
            if(ScissorStack.push(scissor.set(x, y, topWidth, height))){
                drawBarPatch(top, x, y, minTopW, height, patchScale);
                ScissorStack.pop();
            }
        }

        Draw.color();

        Font font = fontScale <= 0.85f && Fonts.smallOutline != null ? Fonts.smallOutline : Fonts.outline;
        float effScale = font == Fonts.smallOutline ? fontScale / (14f / 18f) : fontScale;
        if(Math.abs(effScale - 1f) < 0.06f) effScale = 1f;
        float prevScaleX = font.getData().scaleX, prevScaleY = font.getData().scaleY;
        if(effScale != 1f){
            font.getData().setScale(prevScaleX * effScale, prevScaleY * effScale);
        }
        GlyphLayout lay = Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        try{
            lay.setText(font, name);

            TextureRegion iconRegion = icon == null ? null : icon.get();
            if(iconRegion != null){
                float iconSize = Math.min(height - Scl.scl(2f), Scl.scl(16f));
                float gap = lay.width > 0f ? Scl.scl(4f) : 0f;
                float totalWidth = iconSize + gap + lay.width;
                float startX = x + width / 2f - totalWidth / 2f;

                Draw.color(Color.white, parentAlpha);
                Draw.rect(iconRegion, startX + iconSize / 2f, y + height / 2f, iconSize, iconSize);
                Draw.color();

                if(lay.width > 0f){
                    font.setColor(1f, 1f, 1f, 1f);
                    font.getCache().clear();
                    font.getCache().addText(name, startX + iconSize + gap, y + height / 2f + lay.height / 2f + 1);
                    font.getCache().draw(parentAlpha);
                }
            }else{
                font.setColor(1f, 1f, 1f, 1f);
                font.getCache().clear();
                font.getCache().addText(name, x + width / 2f - lay.width / 2f, y + height / 2f + lay.height / 2f + 1);
                font.getCache().draw(parentAlpha);
            }
        }finally{
            if(effScale != 1f){
                font.getData().setScale(prevScaleX, prevScaleY);
            }
            Pools.free(lay);
        }
    }
}
