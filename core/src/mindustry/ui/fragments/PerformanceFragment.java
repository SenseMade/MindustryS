package mindustry.ui.fragments;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import arc.util.pooling.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.core.*;
import mindustry.entities.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;

import static mindustry.core.PerfCounter.*;

public class PerformanceFragment{
    private static final ObjectMap<PerfCounter, Color> counterToColor = ObjectMap.of(
        buildingUpdate, Pal.items,
        powerUpdate, Pal.powerLight,
        unitUpdate, Color.royal,
        ui, Pal.remove,
        render, Pal.reactorPurple,
        stateUpdate, Color.cyan,
        other, Color.pink,
        entityMisc, Color.sky,
        bulletUpdate, Pal.redDust
    );

    private int[] topFxCounts = {};
    private int[] topFxDataCounts = {};
    private long lastTopFxUpdateMs = -1L;
    private final String[] cachedTopFxLines = {"-", "-", "-"};

    private static Color color(PerfCounter counter){
        return counterToColor.get(counter, Color.white);
    }

    public void build(Group parent){
        parent.fill(t -> {
            t.visible(() -> {
                t.toFront();
                return Core.settings.getBool("showperformance");
            });
            t.touchable = Touchable.childrenOnly;
            t.bottom().left();

            var outer = t.table(Styles.black8, i -> {
                i.margin(6f);
                i.add(new PerfBar()).size(400f, 50f);
            }).padBottom(8f);
            outer.get().touchable = Touchable.disabled;

            t.row();

            var metrics = t.table(Styles.black8, i -> {
                i.margin(3f);
                i.left().top();

                float fscl = 1f;
                i.defaults().left();
                for(PerfCounter counter : displayedCounters){
                    i.label(() -> counter.name() + ": " + Strings.fixed(counter.valueMs(), 1)).style(Styles.outlineLabel).color(color(counter)).with(l -> l.setFontScale(fscl)).row();
                }
                i.label(() -> "wait: " + Strings.fixed(waitValueMs(), 1)).style(Styles.outlineLabel).color(Color.lightGray).with(l -> l.setFontScale(fscl)).row();

                i.add().height(30f).row();

                for(PerfCounter counter : all){
                    if(Structs.contains(displayedCounters, counter)) continue;

                    i.label(() -> counter.name() + ": " + Strings.fixed(counter.valueMs(), 1)).style(Styles.outlineLabel).with(l -> l.setFontScale(fscl)).color(color(counter)).row();
                }

                i.add().height(12f).row();

                i.label(() -> "multicore: " + (MultiCoreConfig.enabled ? "[accent]ON (" + MultiCoreConfig.workerThreads + "t)" : "[lightgray]OFF"))
                    .style(Styles.outlineLabel).with(l -> l.setFontScale(fscl)).row();
                i.label(() -> {
                    if(Vars.logic == null || !Vars.state.isGame()) return "tps: -";
                    var pacer = Vars.logic.tickPacer;
                    if(!pacer.isCapped()){
                        return "tps: " + Core.graphics.getFramesPerSecond() + " [lightgray](uncapped)[]";
                    }
                    return "tps: [accent]" + pacer.measuredTps() + "[] / " + pacer.targetTps()
                        + (pacer.isSlicingActive() ? " [accent](sliced)[]" : " [lightgray](1:1)[]");
                }).style(Styles.outlineLabel).color(Color.cyan).with(l -> l.setFontScale(fscl)).row();
                i.label(() -> {
                    long javaMb = Core.app.getJavaHeap() / 1024 / 1024;
                    if(Vars.android){
                        return "mem: " + javaMb + " / " + (Core.app.getNativeHeap() / 1024 / 1024) + " MB";
                    }
                    return "mem: " + javaMb + " MB";
                }).style(Styles.outlineLabel).color(Pal.lightishGray).with(l -> l.setFontScale(fscl)).row();
                i.collapser(netRow -> {
                    netRow.left();
                    netRow.label(() -> mindustry.net.NetTelemetry.formatPerfMetricsLine(Vars.netClient != null ? Vars.netClient.getPing() : 0))
                        .style(Styles.outlineLabel).color(Pal.lightishGray).with(l -> l.setFontScale(fscl * 0.92f)).left();
                }, false, () -> Vars.net != null && Vars.net.client()).left().row();
                i.label(() -> {
                    boolean active = MultiCoreConfig.useGpuInstancing() && Vars.renderer != null && Vars.renderer.instanced.isAvailable();
                    return "gpuInstancing: " + (active
                        ? "[accent]ON (" + Vars.renderer.instanced.lastFrameInstances() + " quads / " + Vars.renderer.instanced.lastFrameDrawCalls() + " draws)"
                        : "[lightgray]OFF");
                }).style(Styles.outlineLabel).with(l -> l.setFontScale(fscl)).row();
                i.label(() -> {
                    if(Vars.logic == null || !Vars.state.isGame()) return "buildings: -";
                    var pbu = Vars.logic.parallelBuildings();
                    return "buildings: L=" + pbu.localCount() + " T=" + pbu.turretCount() + " tail=" + pbu.tailCount();
                }).style(Styles.outlineLabel).color(Pal.items).with(l -> l.setFontScale(fscl)).row();
                i.table(fxRow -> {
                    fxRow.left();
                    fxRow.label(() -> "effects: " + Groups.effect.size())
                        .style(Styles.outlineLabel).with(l -> l.setFontScale(fscl)).width(140f).left();
                    fxRow.label(() -> "(dedup " + Effect.lastFrameDeduped() + "/f")
                        .style(Styles.outlineLabel).with(l -> l.setFontScale(fscl)).width(128f).left();
                    fxRow.label(() -> "| " + Effect.dedupModeStatusLabel() + " " + Effect.dedupActiveSizeLabel() + ")")
                        .style(Styles.outlineLabel).with(l -> l.setFontScale(fscl)).left();
                }).left().row();
                i.label(() -> "top fx:")
                    .style(Styles.outlineLabel).color(Pal.lightishGray).with(l -> l.setFontScale(fscl * 0.85f)).row();
                for(int rank = 0; rank < cachedTopFxLines.length; rank++){
                    int idx = rank;
                    i.label(() -> "  " + (idx + 1) + ". " + topEffectLine(idx))
                        .style(Styles.outlineLabel).color(Pal.lightishGray).with(l -> l.setFontScale(fscl * 0.85f)).row();
                }
                i.collapser(rp -> {
                    rp.left();
                    rp.defaults().left();
                    rp.label(RenderProfiler::line1)
                        .style(Styles.outlineLabel).color(Pal.reactorPurple).with(l -> l.setFontScale(fscl * 0.85f)).row();
                    rp.label(RenderProfiler::line2)
                        .style(Styles.outlineLabel).color(Pal.lightishGray).with(l -> l.setFontScale(fscl * 0.85f)).row();
                    rp.label(RenderProfiler::line3)
                        .style(Styles.outlineLabel).color(Pal.lightishGray).with(l -> l.setFontScale(fscl * 0.85f)).row();
                }, () -> MultiCoreConfig.profileRender).left().row();
            }).minWidth(400f).left();
            metrics.get().touchable = Touchable.disabled;

            t.row();

            var controls = t.table(Styles.black8, bar -> {
                bar.margin(4f);
                bar.defaults().height(28f).minWidth(76f).padRight(4f);
                bar.button("MC: ON", Styles.flatt, () -> {
                    MultiCoreConfig.enabled = !MultiCoreConfig.enabled;
                    Core.settings.put("multicore", MultiCoreConfig.enabled);
                }).update(b -> b.setText("MC: " + (MultiCoreConfig.enabled ? "[accent]ON[]" : "[lightgray]OFF[]")));
                bar.button("GPU: ON", Styles.flatt, () -> {
                    MultiCoreConfig.gpuInstancing = !MultiCoreConfig.gpuInstancing;
                    Core.settings.put("gpuinstancing", MultiCoreConfig.gpuInstancing);
                }).update(b -> b.setText("GPU: " + (MultiCoreConfig.useGpuInstancing() ? "[accent]ON[]" : "[lightgray]OFF[]")));
                bar.button("Prof: OFF", Styles.flatt, () -> {
                    MultiCoreConfig.profileBuildings = !MultiCoreConfig.profileBuildings;
                    Core.settings.put("profilebuildings", MultiCoreConfig.profileBuildings);
                }).update(b -> b.setText("Prof: " + (MultiCoreConfig.profileBuildings ? "[accent]ON[]" : "[lightgray]OFF[]")));
                bar.button("RProf: OFF", Styles.flatt, () -> {
                    MultiCoreConfig.profileRender = !MultiCoreConfig.profileRender;
                    Core.settings.put("profilerender", MultiCoreConfig.profileRender);
                    if(!MultiCoreConfig.profileRender) RenderProfiler.reset();
                }).padRight(0f).update(b -> b.setText("RProf: " + (MultiCoreConfig.profileRender ? "[accent]ON[]" : "[lightgray]OFF[]")));
            }).left().padTop(4f);
            controls.get().touchable = Touchable.enabled;

            outer.get().toFront();
        });
    }

    private String topEffectLine(int index){
        if(Core.settings.getBool("showperformance")){
            long now = Time.millis();
            if(lastTopFxUpdateMs < 0L || now - lastTopFxUpdateMs >= 250L){
                lastTopFxUpdateMs = now;
                int needed = Math.max(Effect.all.size, 1);
                if(topFxCounts.length < needed){
                    topFxCounts = new int[needed];
                    topFxDataCounts = new int[needed];
                }else{
                    java.util.Arrays.fill(topFxCounts, 0, needed, 0);
                    java.util.Arrays.fill(topFxDataCounts, 0, needed, 0);
                }
                for(EffectState e : Groups.effect){
                    if(e == null || e.effect == null) continue;
                    int id = e.effect.id;
                    if(id >= 0 && id < needed){
                        topFxCounts[id]++;
                        if(e.data != null){
                            topFxDataCounts[id]++;
                        }
                    }
                }
                Effect.formatTopEffectLines(topFxCounts, topFxDataCounts, cachedTopFxLines);
            }
        }
        return index >= 0 && index < cachedTopFxLines.length ? cachedTopFxLines[index] : "-";
    }

    public static float waitValueMs(){
        float sum = 0f;
        for(var counter : displayedCounters){
            sum += counter.valueMs();
        }
        return Math.max(0f, frame.valueMs() - sum);
    }

    static class PerfBar extends Element{

        @Override
        public void draw(){
            Vec2 mouse = screenToLocalCoordinates(Core.input.mouse()).add(x, y);
            float sum = 0;
            for(var counter : displayedCounters) sum += counter.valueMs();
            float total = Math.max(sum, frame.valueMs());
            float accumulator = 0f;
            String hoveredText = null;

            Draw.color(Color.darkGray);
            Fill.crect(x, y, width, height);

            for(var counter : PerfCounter.displayedCounters){
                float value = Math.max(0f, counter.valueMs());
                Draw.color(color(counter));

                float rx = x + accumulator / total * width, ry = y, rw = width * value/total, rh = height;

                Fill.crect(rx, ry, rw, rh);
                if(Rect.contains(rx, ry, rw, rh, mouse.x, mouse.y)){
                    hoveredText = Strings.insertSpaces(Strings.capitalize(counter.name())) + ": " + Strings.fixed(value, 1);
                }
                accumulator += value;
            }
            if(hoveredText == null && total > sum){
                float rx = x + accumulator / total * width;
                float rw = width - (accumulator / total * width);
                if(Rect.contains(rx, y, rw, height, mouse.x, mouse.y)){
                    hoveredText = "Wait: " + Strings.fixed(Math.max(0f, total - sum), 1);
                }
            }
            Draw.color();

            if(hoveredText != null){
                float offset = Scl.scl(30f);
                GlyphLayout layout = Pools.obtain(GlyphLayout.class, GlyphLayout::new);
                layout.setText(Fonts.outline, hoveredText);
                Draw.color(0f, 0f, 0f, 0.5f);
                float pad = Scl.scl(4f);
                Fill.crect(mouse.x + offset - pad, mouse.y - offset - layout.height - pad, layout.width + pad*2f, layout.height + pad*2f);
                Draw.color();
                Fonts.outline.draw(hoveredText, mouse.x + offset, mouse.y - offset);
                Pools.free(layout);
            }
        }
    }
}
