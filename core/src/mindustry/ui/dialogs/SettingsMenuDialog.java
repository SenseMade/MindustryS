package mindustry.ui.dialogs;

import arc.*;
import arc.files.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.Texture.*;
import arc.input.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.TextButton.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.async.*;
import mindustry.content.*;
import mindustry.content.TechTree.*;
import mindustry.core.*;
import mindustry.ctype.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.input.*;
import mindustry.mod.data.*;
import mindustry.type.*;
import mindustry.ui.*;

import java.io.*;
import java.util.zip.*;

import static arc.Core.*;
import static mindustry.Vars.*;

public class SettingsMenuDialog extends BaseDialog{
    public SettingsTable graphics;
    public SettingsTable game;
    public SettingsTable sound;
    public SettingsTable dev;
    public SettingsTable main;

    private Table prefs;
    private Table menu;
    private BaseDialog dataDialog;
    private BaseDialog planetDataDialog;
    private Planet planet = Planets.serpulo;
    private Seq<SettingsCategory> categories = new Seq<>();

    public SettingsMenuDialog(){
        super(bundle.get("settings", "Settings"));
        addCloseButton();

        cont.add(main = new SettingsTable());
        shouldPause = true;

        shown(() -> {
            back();
            rebuildMenu();
        });

        int[] lastRebuildSize = {Core.graphics.getWidth(), Core.graphics.getHeight()};
        onResize(() -> {
            if(lastRebuildSize[0] != Core.graphics.getWidth() || lastRebuildSize[1] != Core.graphics.getHeight()){
                graphics.rebuild();
                sound.rebuild();
                game.rebuild();
                dev.rebuild();
                updateScrollFocus();
                lastRebuildSize[0] = Core.graphics.getWidth();
                lastRebuildSize[1] = Core.graphics.getHeight();
            }
        });

        cont.clearChildren();
        cont.remove();
        buttons.remove();

        menu = new Table(Tex.button);

        game = new SettingsTable();
        graphics = new SettingsTable();
        sound = new SettingsTable();
        dev = new SettingsTable();

        prefs = new Table();
        prefs.top();
        prefs.margin(14f);

        rebuildMenu();

        prefs.clearChildren();
        prefs.add(menu);

        planetDataDialog = new BaseDialog("@settings.data");
        planetDataDialog.addCloseButton();

        planetDataDialog.cont.table(Tex.button, t -> {
            t.defaults().size(280f, 60f).left();
            TextButtonStyle style = Styles.flatt;

            t.button(bundle.format("settings.planetselect", "[#" + planet.iconColor + "]" + planet.localizedName), Icon.planet, style, () -> {
                BaseDialog dialog = new BaseDialog("");
                dialog.cont.pane(p -> {
                    p.background(Tex.button);
                    int i = 0;

                    for(var plan : content.planets()){
                        if(plan.generator == null || plan.sectors.size == 0 || !plan.accessible) continue;

                        p.button(plan.localizedName, Styles.flatTogglet, () -> {
                            planet = plan;
                            dialog.hide();
                        }).size(110f, 45f).checked(planet == plan);

                        if(++i % 4 == 0){
                            p.row();
                        }
                    }
                });
                dialog.setFillParent(false);
                dialog.addCloseButton();
                dialog.show();
            }).marginLeft(4).get().getLabel().setText(() -> bundle.format("settings.planetselect", "[#" + planet.iconColor + "]" + planet.localizedName));

            t.row();

            t.button("@settings.clearplanetresearch", Icon.trash, style, () -> {
                ui.showConfirm("@confirm", bundle.format("settings.clearplanetresearch.confirm", planet.localizedName), () -> {
                    universe.clearLoadoutInfo();
                    for(TechNode node : TechTree.all){
                        if(node.rootNode == planet.techTree){
                            node.reset();
                        }
                    }
                    content.each(c -> {
                        if(c instanceof UnlockableContent u && u.databaseTabs.contains(planet)){
                            u.clearUnlock();
                        }
                    });
                    settings.remove("unlocks");
                });
            }).marginLeft(4);

            t.row();

            t.button("@settings.clearplanetcampaignsaves", Icon.trash, style, () -> {
                ui.showConfirm("@confirm", bundle.format("settings.clearplanetcampaignsaves.confirm", planet.localizedName), () -> {
                    planet.clearStats();
                    boolean any = false;
                    for(var sec : planet.sectors){
                        sec.clearInfo();
                        if(sec.save != null){
                            any = true;
                            sec.save.delete();
                            sec.save = null;
                        }
                    }
                    if(any){
                        planet.reloadMeshAsync();
                    }

                    for(var slot : control.saves.getSaveSlots().copy()){
                        if(slot.isSector() && slot.getSector().planet == planet){
                            slot.delete();
                        }
                    }
                });
            }).marginLeft(4);

            t.row();
        });

        dataDialog = new BaseDialog("@settings.data");
        dataDialog.addCloseButton();

        dataDialog.cont.table(Tex.button, t -> {
            t.defaults().size(280f, 60f).left();
            TextButtonStyle style = Styles.flatt;

            t.button("@settings.cleardata", Icon.trash, style, () -> ui.showConfirm("@confirm", "@settings.clearall.confirm", () -> {
                ObjectMap<String, Object> map = new ObjectMap<>();
                for(String value : Core.settings.keys()){
                    if(value.contains("usid") || value.contains("uuid")){
                        map.put(value, Core.settings.get(value, null));
                    }
                }
                Core.settings.clear();
                Core.settings.putAll(map);

                for(Fi file : dataDirectory.list()){
                    file.deleteDirectory();
                }

                Core.app.exit();
            })).marginLeft(4);

            t.row();

            t.button("@settings.clearplanetdata", Icon.trash, style, () -> planetDataDialog.show()).marginLeft(4).row();

            t.button("@settings.clearsaves", Icon.trash, style, () -> {
                ui.showConfirm("@confirm", "@settings.clearsaves.confirm", () -> {
                    control.saves.deleteAll();
                });
            }).marginLeft(4);

            t.row();

            t.button("@settings.clearresearch", Icon.trash, style, () -> {
                ui.showConfirm("@confirm", "@settings.clearresearch.confirm", () -> {
                    universe.clearLoadoutInfo();
                    for(TechNode node : TechTree.all){
                        node.reset();
                    }
                    content.each(c -> {
                        if(c instanceof UnlockableContent u){
                            u.clearUnlock();
                        }
                    });
                    settings.remove("unlocks");
                });
            }).marginLeft(4);

            t.row();

            t.button("@settings.clearcampaignsaves", Icon.trash, style, () -> {
                ui.showConfirm("@confirm", "@settings.clearcampaignsaves.confirm", () -> {
                    for(var planet : content.planets()){
                        planet.clearStats();
                        boolean any = false;
                        for(var sec : planet.sectors){
                            sec.clearInfo();
                            if(sec.save != null){
                                any = true;
                                sec.save.delete();
                                sec.save = null;
                            }
                        }
                        if(any){
                            planet.reloadMeshAsync();
                        }
                    }

                    for(var slot : control.saves.getSaveSlots().copy()){
                        if(slot.isSector()){
                            slot.delete();
                        }
                    }
                });
            }).marginLeft(4);

            t.row();

            t.button("@data.export", Icon.upload, style, () -> {
                FileChooser.export("mindustry-data-export", "zip", this::exportData);
            }).marginLeft(4);

            t.row();

            t.button("@data.import", Icon.download, style, () -> ui.showConfirm("@confirm", "@data.import.confirm", () -> FileChooser.open("zip").submit(file -> {
                try{
                    importData(file);
                    mapPreviewDirectory.deleteDirectory();
                    control.saves.resetSave();
                    state = new GameState();
                    Core.app.exit();
                }catch(IllegalArgumentException e){
                    ui.showErrorMessage("@data.invalid");
                }catch(Exception e){
                    Log.err(e);
                    if(e.getMessage() == null || !e.getMessage().contains("too short")){
                        ui.showException(e);
                    }else{
                        ui.showErrorMessage("@data.invalid");
                    }
                }
            }))).marginLeft(4);

            if(!mobile){
                t.row();
                t.button("@data.openfolder", Icon.folder, style, () -> Core.app.openFolder(Core.settings.getDataDirectory().absolutePath())).marginLeft(4);
            }

            t.row();

            t.button("@crash.export", Icon.upload, style, () -> {
                if(settings.getDataDirectory().child("crashes").list().length == 0 && !settings.getDataDirectory().child("last_log.txt").exists()){
                    ui.showInfo("@crash.none");
                }else{
                    FileChooser.export("logs", "txt", file -> file.writeString(getLogs()));
                }
            }).marginLeft(4);
        });

        row();
        pane(prefs).grow().top();
        row();
        add(buttons).fillX();

        addSettings();
    }

    String getLogs(){
        Fi log = settings.getDataDirectory().child("last_log.txt");

        StringBuilder out = new StringBuilder();
        for(Fi fi : settings.getDataDirectory().child("crashes").list()){
            out.append(fi.name()).append("\n\n").append(fi.readString()).append("\n");
        }

        if(log.exists()){
            out.append("\nlast log:\n").append(log.readString());
        }

        return out.toString();
    }

    /** Adds a custom settings category, with the icon being the specified region. */
    public void addCategory(String name, @Nullable String region, Cons<SettingsTable> builder){
        categories.add(new SettingsCategory(name, region == null ? null : new TextureRegionDrawable(atlas.find(region)), builder));
    }

    /** Adds a custom settings category, for use in mods. The specified consumer should add all relevant mod settings to the table. */
    public void addCategory(String name, @Nullable Drawable icon, Cons<SettingsTable> builder){
        categories.add(new SettingsCategory(name, icon, builder));
    }

    /** Adds a custom settings category, for use in mods. The specified consumer should add all relevant mod settings to the table. */
    public void addCategory(String name, Cons<SettingsTable> builder){
        addCategory(name, (Drawable)null, builder);
    }

    public Seq<SettingsCategory> getCategories(){
        return categories;
    }

    void rebuildMenu(){
        menu.clearChildren();

        TextButtonStyle style = Styles.flatt;

        float marg = 8f, isize = iconMed;

        menu.defaults().size(300f, 60f);
        menu.button("@settings.game", Icon.settings, style, isize, () -> visible(0)).marginLeft(marg).row();
        menu.button("@settings.graphics", Icon.image, style, isize, () -> visible(1)).marginLeft(marg).row();
        menu.button("@settings.sound", Icon.volumeUp, style, isize, () -> visible(2)).marginLeft(marg).row();
        menu.button("@settings.language", Icon.chat, style, isize, ui.language::show).marginLeft(marg).row();
        if(!mobile || Core.settings.getBool("keyboard")){
            menu.button("@settings.controls", Icon.move, style, isize, ui.controls::show).marginLeft(marg).row();
        }

        menu.button("@settings.data", Icon.save, style, isize, () -> dataDialog.show()).marginLeft(marg).row();
        menu.button("@settings.dev", Icon.fileCode, style, isize, () -> visible(3)).marginLeft(marg).row();

        int i = 4;
        for(var cat : categories){
            int index = i;
            if(cat.icon == null){
                menu.button(cat.name, style, () -> visible(index)).marginLeft(marg).row();
            }else{
                menu.button(cat.name, cat.icon, style, isize, () -> visible(index)).with(b -> ((Image)b.getChildren().get(1)).setScaling(Scaling.fit)).marginLeft(marg).row();
            }
            i++;
        }
    }

    void addSettings(){
        sound.checkPref("alwaysmusic", false);
        sound.sliderPref("musicvol", 100, 0, 100, 1, i -> i + "%");
        sound.sliderPref("sfxvol", 100, 0, 100, 1, i -> i + "%");
        sound.sliderPref("ambientvol", 100, 0, 100, 1, i -> i + "%");
        sound.checkPref("qol.balancedaudio", true, b -> ForkQoL.balancedAudio = b);
        sound.checkPref("qol.muteonbackground", true, b -> {
            ForkQoL.muteOnBackground = b;
            if(control != null && control.sound != null){
                control.sound.refreshBackgroundMute();
            }
        });
        sound.pref(new SettingsMenuDialog.SettingsTable.Setting("audiobalancer"){
            @Override
            public void add(SettingsMenuDialog.SettingsTable table){
                table.button("@audiobalancer", Icon.volumeUp, () -> {
                    if(ui != null && ui.audioBalancer != null){
                        ui.audioBalancer.show();
                    }
                }).marginLeft(14f).width(240f).height(48f).left().padTop(6f);
                table.row();
            }
        });

        game.sliderPref("saveinterval", 60, 10, 5 * 120, 10, i -> Core.bundle.format("setting.seconds", i));

        if(mobile){
            game.checkPref("autotarget", true);
            game.checkPref("keyboard", false, val -> {
                control.setInput(val ? new DesktopInput() : new MobileInput());
                input.setUseKeyboard(val);
            });
            if(Core.settings.getBool("keyboard")){
                control.setInput(new DesktopInput());
                input.setUseKeyboard(true);
            }

        }
        //the issue with touchscreen support on desktop is that:
        //1) I can't test it
        //2) the SDL backend doesn't support multitouch
        /*else{
            game.checkPref("touchscreen", false, val -> control.setInput(!val ? new DesktopInput() : new MobileInput()));
            if(Core.settings.getBool("touchscreen")){
                control.setInput(new MobileInput());
            }
        }*/

        game.checkPref("communityservers", true, val -> {
            defaultServers.clear();
            if(val){
                JoinDialog.fetchServers();
            }
        });

        game.checkPref("savecreate", true);
        game.checkPref("blockreplace", true);
        game.checkPref("conveyorpathfinding", true);
        game.checkPref("hints", true);

        if(!mobile){
            game.checkPref("backgroundpause", true);
            game.checkPref("buildautopause", false);
            game.checkPref("distinctcontrolgroups", true);
        }

        game.checkPref("doubletapmine", false);
        game.checkPref("commandmodehold", true);

        if(steam){
            game.sliderPref("playerlimit", 16, 2, 32, i -> {
                platform.updateLobby();
                return i + "";
            });
        }

        graphics.sliderPref("uiEdgePadding", 0, 0, 100, s -> s + "px", s -> {
            if(ui != null){
                ui.updateMargins();
                Core.scene.resize(Core.graphics.getWidth(), Core.graphics.getHeight());
            }
        });

        int[] lastUiScale = {settings.getInt("uiscale", 100)};

        graphics.sliderPref("uiscale", 100, 25, 300, 5, s -> {
            //if the user changed their UI scale, but then put it back, don't consider it 'changed'
            Core.settings.put("uiscalechanged", s != lastUiScale[0]);
            return s + "%";
        });

        graphics.sliderPref("screenshake", 4, 0, 8, i -> (i / 4f) + "x");

        graphics.sliderPref("bloomintensity", 6, 0, 16, i -> (int)(i / 4f * 100f) + "%");
        graphics.sliderPref("bloomblur", 2, 1, 16, i -> i + "x");

        graphics.sliderPref("fpscap", 240, 10, 245, 5, s -> {
            if(ios){
                Core.graphics.setPreferredFPS(s > 240 ? 0 : s);
            }
            return (s > 240 ? Core.bundle.get("setting.fpscap.none") : Core.bundle.format("setting.fpscap.text", s));
        });

        if(ios){
            int value = Core.settings.getInt("fpscap", 240);
            Core.graphics.setPreferredFPS(value > 240 ? 0 : value);
        }

        graphics.sliderPref("chatopacity", 100, 0, 100, 5, s -> s + "%");
        graphics.sliderPref("lasersopacity", 100, 0, 100, 5, s -> {
            if(ui.settings != null){
                Core.settings.put("preferredlaseropacity", s);
            }
            return s + "%";
        });

        graphics.sliderPref("unitlaseropacity", 100, 0, 100, 5, s -> s + "%");
        graphics.sliderPref("bridgeopacity", 100, 0, 100, 5, s -> s + "%");

        graphics.sliderPref("maxmagnificationmultiplierpercent", 100, 100, 200, 25, s -> {
            if(ui.settings != null){
                Core.settings.put("maxzoomingamemultiplier", (float)s / 100.0f);
            }
            return s + "%";
        });

        graphics.sliderPref("minmagnificationmultiplierpercent", 100, 100, 300, 25, s -> {
            if(ui.settings != null){
                Core.settings.put("minzoomingamemultiplier", (float)s / 100.0f);
            }
            return s + "%";
        });

        if(!mobile){
            graphics.checkPref("vsync", true, b -> Core.graphics.setVSync(b));
            graphics.checkPref("fullscreen", false, b -> platform.setFullscreen(b));

            Core.graphics.setVSync(Core.settings.getBool("vsync"));

            if(Core.settings.getBool("fullscreen")){
                Core.app.post(() -> platform.setFullscreen(true));
            }
        }else if(!ios){
            graphics.checkPref("landscape", false, b -> {
                if(b){
                    platform.beginForceLandscape();
                }else{
                    platform.endForceLandscape();
                }
            });

            if(Core.settings.getBool("landscape")){
                platform.beginForceLandscape();
            }
        }

        graphics.checkPref("effects", true);
        graphics.checkPref("atmosphere", true);
        graphics.checkPref("drawlight", true);
        settings.defaults("qol.lightresolution", ForkQoL.LIGHT_RES_HIGH);
        ForkQoL.lightResolution = arc.math.Mathf.clamp(settings.getInt("qol.lightresolution", ForkQoL.LIGHT_RES_HIGH), ForkQoL.LIGHT_RES_HIGH, ForkQoL.LIGHT_RES_LOW);
        graphics.pref(new SettingsTable.Setting("qol.lightresolution"){
            final String[] keys = {"@setting.qol.lightresolution.high", "@setting.qol.lightresolution.medium", "@setting.qol.lightresolution.low"};

            @Override
            public void add(SettingsTable t){
                ForkQoL.lightResolution = arc.math.Mathf.clamp(settings.getInt(name, ForkQoL.LIGHT_RES_HIGH), ForkQoL.LIGHT_RES_HIGH, ForkQoL.LIGHT_RES_LOW);

                Table row = new Table();
                row.left();
                row.add(title, Styles.outlineLabel).left().padRight(12f);

                Table btns = new Table();
                btns.left();
                for(int i = 0; i < keys.length; i++){
                    final int mode = i;
                    TextButton btn = btns.button(keys[i], Styles.togglet, () -> {
                        settings.put(name, mode);
                        ForkQoL.lightResolution = mode;
                    }).height(36f).minWidth(86f).padRight(4f).get();
                    btn.marginLeft(10f).marginRight(10f);
                    btn.getLabel().setWrap(false);
                    btn.getLabel().setFontScale(0.88f);
                    btn.update(() -> btn.setChecked(ForkQoL.lightResolution == mode));
                }

                row.add(btns).left();
                addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).get());
                t.row();
            }
        });
        graphics.checkPref("destroyedblocks", true);
        graphics.checkPref("hidedecorativeblocks", false, b -> {
            ForkQoL.hideDecorativeBlocks = b;
            if(renderer != null && renderer.blocks != null && world != null && world.tiles != null && !state.isMenu()){
                renderer.blocks.reload();
            }
        });
        graphics.checkPref("blockstatus", false);
        graphics.checkPref("playerchat", true);
        if(!mobile){
            graphics.checkPref("coreitems", true);
        }
        graphics.checkPref("minimap", !mobile);
        settings.defaults("qol.minimapquality", ForkQoL.MINIMAP_DETAILED_SPRITES);
        ForkQoL.minimapQuality = arc.math.Mathf.clamp(settings.getInt("qol.minimapquality", ForkQoL.MINIMAP_DETAILED_SPRITES), ForkQoL.MINIMAP_VANILLA, ForkQoL.MINIMAP_DETAILED_SPRITES);
        graphics.pref(new SettingsTable.Setting("qol.minimapquality"){
            final String[] keys = {"@setting.qol.minimapquality.vanilla", "@setting.qol.minimapquality.blockcolors", "@setting.qol.minimapquality.sprites"};

            @Override
            public void add(SettingsTable t){
                ForkQoL.minimapQuality = arc.math.Mathf.clamp(settings.getInt(name, ForkQoL.MINIMAP_DETAILED_SPRITES), ForkQoL.MINIMAP_VANILLA, ForkQoL.MINIMAP_DETAILED_SPRITES);

                Table row = new Table();
                row.left();
                row.add(title, Styles.outlineLabel).left().padRight(12f);

                Table btns = new Table();
                btns.left();
                for(int i = 0; i < keys.length; i++){
                    final int mode = i;
                    TextButton btn = btns.button(keys[i], Styles.togglet, () -> {
                        settings.put(name, mode);
                        ForkQoL.minimapQuality = mode;
                        if(renderer != null && renderer.minimap != null){
                            renderer.minimap.rebuildForQualityChange();
                        }
                    }).height(36f).minWidth(100f).padRight(4f).get();
                    btn.marginLeft(10f).marginRight(10f);
                    btn.getLabel().setWrap(false);
                    btn.getLabel().setFontScale(0.88f);
                    btn.update(() -> btn.setChecked(ForkQoL.minimapQuality == mode));
                }

                row.add(btns).left();
                addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).get());
                t.row();
            }
        });
        graphics.checkPref("smoothcamera", true);
        if(!mobile){
            graphics.checkPref("detach-camera", false);
        }
        graphics.checkPref("position", false);
        if(!mobile){
            graphics.checkPref("mouseposition", false);
        }
        graphics.checkPref("fps", false);
        graphics.checkPref("playerindicators", true);
        graphics.checkPref("showpings", true);
        graphics.checkPref("showotherbuildplans", true);
        graphics.checkPref("indicators", true);
        graphics.checkPref("showweather", true);
        graphics.checkPref("animatedwater", true);

        graphics.checkPref("bloom", true, val -> renderer.toggleBloom(val));
        settings.defaults("qol.bloomresolution", ForkQoL.BLOOM_RES_FULL);
        ForkQoL.bloomResolution = arc.math.Mathf.clamp(settings.getInt("qol.bloomresolution", ForkQoL.BLOOM_RES_FULL), ForkQoL.BLOOM_RES_FULL, ForkQoL.BLOOM_RES_QUARTER);
        graphics.pref(new SettingsTable.Setting("qol.bloomresolution"){
            final String[] keys = {"@setting.qol.bloomresolution.full", "@setting.qol.bloomresolution.half", "@setting.qol.bloomresolution.quarter"};

            @Override
            public void add(SettingsTable t){
                ForkQoL.bloomResolution = arc.math.Mathf.clamp(settings.getInt(name, ForkQoL.BLOOM_RES_FULL), ForkQoL.BLOOM_RES_FULL, ForkQoL.BLOOM_RES_QUARTER);

                Table row = new Table();
                row.left();
                row.add(title, Styles.outlineLabel).left().padRight(12f);

                Table btns = new Table();
                btns.left();
                for(int i = 0; i < keys.length; i++){
                    final int mode = i;
                    TextButton btn = btns.button(keys[i], Styles.togglet, () -> {
                        settings.put(name, mode);
                        ForkQoL.bloomResolution = mode;
                    }).height(36f).minWidth(86f).padRight(4f).get();
                    btn.marginLeft(10f).marginRight(10f);
                    btn.getLabel().setWrap(false);
                    btn.getLabel().setFontScale(0.88f);
                    btn.update(() -> btn.setChecked(ForkQoL.bloomResolution == mode));
                }

                row.add(btns).left();
                addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).get());
                t.row();
            }
        });

        graphics.checkPref("pixelate", false, val -> {
            if(val){
                Events.fire(Trigger.enablePixelation);
            }
        });

        //iOS (and possibly Android) devices do not support linear filtering well, so disable it
        graphics.checkPref("linear", !mobile, b -> {
            for(Texture tex : Core.atlas.getTextures()){
                TextureFilter filter = b ? TextureFilter.linear : TextureFilter.nearest;
                tex.setFilter(filter, filter);
            }
        });

        if(Core.settings.getBool("linear")){
            for(Texture tex : Core.atlas.getTextures()){
                TextureFilter filter = TextureFilter.linear;
                tex.setFilter(filter, filter);
            }
        }

        graphics.checkPref("skipcoreanimation", false);
        graphics.checkPref("hidedisplays", false);
        graphics.checkPref("logiclocalization", true);

        if(OS.isMac){
            graphics.checkPref("macnotch", false);
        }

        if(!mobile){
            Core.settings.put("swapdiagonal", false);
        }

        dev.checkPref("console", false, val -> {
            if(val == false && ui.consolefrag != null){
                ui.consolefrag.close();
            }
        });
        dev.checkPref("drawhitboxes", false);
        dev.checkPref("showperformance", false);
        dev.checkPref("profilebuildings", false, b -> MultiCoreConfig.profileBuildings = b);
        dev.checkPref("profilerender", false, b -> {
            MultiCoreConfig.profileRender = b;
            if(!b) mindustry.graphics.RenderProfiler.reset();
        });

        if(!Core.settings.has("effectdedupmode") && Core.settings.has("effectdedup")){
            Core.settings.put("effectdedupmode", Core.settings.getBool("effectdedup", true) ? MultiCoreConfig.DEDUP_DYNAMIC : MultiCoreConfig.DEDUP_OFF);
        }
        settings.defaults("multicore", true, "gpuinstancing", true, "effectdedupmode", MultiCoreConfig.DEDUP_DYNAMIC);
        MultiCoreConfig.enabled = Core.settings.getBool("multicore", true);
        MultiCoreConfig.gpuInstancing = Core.settings.getBool("gpuinstancing", true);
        MultiCoreConfig.setEffectDedupMode(Core.settings.getInt("effectdedupmode", MultiCoreConfig.DEDUP_DYNAMIC));
        MultiCoreConfig.profileBuildings = Core.settings.getBool("profilebuildings", false);
        MultiCoreConfig.profileRender = Core.settings.getBool("profilerender", false);

        if(!ios){
            dev.checkPref("modcrashdisable", true);
        }

        ForkQoL.syncFromSettings();
        addCategory("MindustryS", Icon.settings, table -> {
            table.pref(new SettingsTable.Setting(null){
                @Override
                public void add(SettingsTable t){
                    ForkQoL.syncFromSettings();
                    MultiCoreConfig.enabled = Core.settings.getBool("multicore", true);
                    MultiCoreConfig.gpuInstancing = Core.settings.getBool("gpuinstancing", true);
                    MultiCoreConfig.setEffectDedupMode(Core.settings.getInt("effectdedupmode", MultiCoreConfig.DEDUP_DYNAMIC));
                }
            });

            addQoLSection(table, "@setting.qol.section.performance");
            table.pref(new SettingsTable.Setting("qol.perfpreset"){
                @Override
                public void add(SettingsTable t){
                    Table block = new Table();
                    block.left();

                    Table row = new Table();
                    row.left();
                    row.add(title, Styles.outlineLabel).left().padRight(12f);

                    Table btns = new Table();
                    btns.left();
                    for(ForkQoL.PerformancePreset preset : ForkQoL.PerformancePreset.all){
                        TextButton btn = btns.button(preset.labelKey(), Styles.togglet, () -> {
                            ForkQoL.applyPerformancePreset(preset);
                            Core.app.post(() -> {
                                t.rebuild();
                                graphics.rebuild();
                            });
                        }).height(36f).minWidth(84f).padRight(4f).get();
                        btn.marginLeft(10f).marginRight(10f);
                        btn.getLabel().setWrap(false);
                        btn.getLabel().setFontScale(0.88f);
                        btn.update(() -> btn.setChecked(ForkQoL.detectActivePerformancePreset() == preset));
                    }
                    row.add(btns).left();
                    block.add(row).left().row();

                    Label summary = block.label(() -> {
                        ForkQoL.PerformancePreset active = ForkQoL.detectActivePerformancePreset();
                        if(active == null){
                            return "[lightgray]" + Core.bundle.get("setting.qol.perfpreset.custom.summary", "Custom — modified individual performance or graphics settings.") + "[]";
                        }
                        return "[lightgray]" + Core.bundle.get(active.summaryKey(), "") + "[]";
                    }).style(Styles.outlineLabel).left().wrap().width(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).padTop(4f).get();
                    summary.setFontScale(0.84f);

                    addDesc(t.add(block).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).padBottom(4f).get());
                    t.row();
                }
            });
            table.checkPref("multicore", true, b -> MultiCoreConfig.enabled = b);
            table.checkPref("gpuinstancing", true, b -> MultiCoreConfig.gpuInstancing = b);
            table.checkPref("qol.zoomlod", true, b -> ForkQoL.zoomLod = b);
            table.pref(new SettingsTable.Setting("effectdedupmode"){
                final String[] keys = {
                    "@setting.effectdedupmode.off",
                    "@setting.effectdedupmode.conservative",
                    "@setting.effectdedupmode.balanced",
                    "@setting.effectdedupmode.aggressive",
                    "@setting.effectdedupmode.dynamic"
                };

                @Override
                public void add(SettingsTable t){
                    MultiCoreConfig.setEffectDedupMode(settings.getInt(name, MultiCoreConfig.DEDUP_DYNAMIC));

                    Table row = new Table();
                    row.left();
                    row.add(title, Styles.outlineLabel).left().padRight(12f);

                    Table btns = new Table();
                    btns.left();
                    for(int i = 0; i < keys.length; i++){
                        final int mode = i;
                        TextButton btn = btns.button(keys[i], Styles.togglet, () -> {
                            settings.put(name, mode);
                            MultiCoreConfig.setEffectDedupMode(mode);
                        }).height(36f).minWidth(80f).padRight(4f).get();
                        btn.marginLeft(10f).marginRight(10f);
                        btn.getLabel().setWrap(false);
                        btn.getLabel().setFontScale(0.88f);
                        btn.update(() -> btn.setChecked(MultiCoreConfig.effectDedupMode == mode));
                    }

                    row.add(btns).left();
                    addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).get());
                    t.row();
                }
            });
            table.sliderPref("qol.simtickcap", SimTickPacer.SLIDER_UNCAPPED_VALUE, SimTickPacer.MIN_CAP_TPS, SimTickPacer.SLIDER_UNCAPPED_VALUE, SimTickPacer.SLIDER_STEP_TPS, s -> {
                int cap = s > SimTickPacer.MAX_CAP_TPS ? SimTickPacer.TPS_UNCAPPED : s;
                ForkQoL.simTickCap = cap;
                return cap <= 0
                    ? Core.bundle.get("setting.qol.simtickcap.none", "Uncapped")
                    : Core.bundle.format("setting.qol.simtickcap.text", cap);
            });

            addQoLSection(table, "@setting.qol.section.camera");
            table.sliderPref("qol.minzoompct", 100, 20, 200, 10, i -> {
                ForkQoL.minZoomMult = i / 100f;
                return i + "%";
            });
            table.sliderPref("qol.maxzoompct", 100, 100, 300, 10, i -> {
                ForkQoL.maxZoomMult = i / 100f;
                return i + "%";
            });

            addQoLSection(table, "@setting.qol.section.overlays");
            table.checkPref("qol.unitbars", true, b -> ForkQoL.unitBars = b);
            table.checkPref("qol.unitstatustimers", true, b -> ForkQoL.unitStatusTimers = b);
            table.checkPref("qol.unititemcounts", true, b -> ForkQoL.unitItemCounts = b);
            table.checkPref("qol.turretranges", false, b -> ForkQoL.turretRanges = b);
            table.checkPref("qol.enemyturretranges", true, b -> ForkQoL.enemyTurretRanges = b);
            table.sliderPref("qol.rangeopacity", 80, 10, 100, 5, i -> {
                ForkQoL.rangeOpacity = i / 100f;
                return i + "%";
            });
            table.checkPref("qol.placeitemranges", true, b -> ForkQoL.placeItemRanges = b);
            table.checkPref("qol.enemyhoverinfo", true, b -> ForkQoL.enemyHoverInfo = b);
            table.checkPref("qol.buildprogress", true, b -> ForkQoL.buildProgress = b);
            table.checkPref("qol.driverlines", false, b -> ForkQoL.driverLines = b);

            addQoLSection(table, "@setting.qol.section.combatlogic");
            table.checkPref("qol.logiclinks", true, b -> ForkQoL.logicLinks = b);
            table.sliderPref("qol.logicvarmaxrows", 12, 0, 40, 1, i -> {
                ForkQoL.logicVarMaxRows = i;
                return i == 0 ? Core.bundle.get("off") : i + "";
            });
            table.sliderPref("qol.logicvarfontpct", 100, 50, 150, 5, i -> {
                ForkQoL.logicVarFontScale = i / 100f;
                return i + "%";
            });
            table.checkPref("qol.damagepopup", true, b -> ForkQoL.damagePopup = b);
            table.sliderPref("qol.damagepopupmin", 10, 1, 100, 5, i -> {
                ForkQoL.damagePopupMin = i;
                return Core.bundle.format("setting.qol.value.dmg", i);
            });

            addQoLSection(table, "@setting.qol.section.hud");
            table.checkPref("qol.leftsidebar", true, b -> {
                ForkQoL.leftSidebar = b;
                if(!b && ui != null && ui.sidebarfrag != null){
                    ui.sidebarfrag.onDisabled();
                }
            });
            if(!mobile){
                table.pref(new SettingsTable.Setting("qol.sidebartools.manage"){
                    @Override
                    public void add(SettingsTable t){
                        Table row = new Table();
                        row.left();
                        row.add(title, Styles.outlineLabel).left().padRight(12f);
                        row.button("@sidebar.tools.manage.open", Icon.settingsSmall, Styles.flatt, () -> {
                            if(ui != null && ui.sidebarfrag != null){
                                ui.sidebarfrag.showManageToolsDialog();
                            }else{
                                new mindustry.ui.sidebar.SidebarToolsManageDialog().show();
                            }
                        }).height(36f).padLeft(4f).padRight(8f);
                        addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(5f).get());
                        t.row();
                    }
                });
            }
            table.checkPref("qol.blockserveroverlays", false, b -> {
                ForkQoL.blockServerOverlays = b;
                if(ui != null){
                    if(b){
                        ui.clearServerOverlays();
                    }else if(ui.sidebarfrag != null){
                        ui.sidebarfrag.alerts.clearBlockedOverlayAlert();
                    }
                }
            });
            table.sliderPref("qol.poweralertwarnsec", 60, 0, ForkQoL.POWER_ALERT_ALWAYS, 10, i -> {
                ForkQoL.powerAlertWarnSec = i;
                if(i <= 0) return Core.bundle.get("setting.qol.value.downonly", "Down Only");
                if(i >= ForkQoL.POWER_ALERT_ALWAYS) return Core.bundle.get("setting.qol.value.always", "Always");
                return i >= 60 ? (i / 60) + "m" + (i % 60 > 0 ? " " + (i % 60) + "s" : "") : i + "s";
            });
            table.sliderPref("qol.alerthistorymin", 5, 1, ForkQoL.ALERT_HISTORY_FOREVER, 1, i -> {
                ForkQoL.alertHistoryMin = i;
                return i >= ForkQoL.ALERT_HISTORY_FOREVER ? Core.bundle.get("setting.qol.value.forever", "Forever") : i + "m";
            });
            table.checkPref("qol.coreitemrates", true, b -> ForkQoL.coreItemRates = b);
            table.checkPref("qol.coreitemshowzero", true, b -> ForkQoL.coreItemShowZero = b);
            table.sliderPref("qol.coreitemcols", 4, 2, 10, 1, i -> {
                ForkQoL.coreItemCols = i;
                return i + "";
            });
            table.checkPref("qol.multiwaveskip", true, b -> ForkQoL.multiWaveSkip = b);
            if(!mobile){
                table.checkPref("qol.pressreleaseconfig", true, b -> ForkQoL.pressReleaseConfig = b);
            }
            table.checkPref("qol.consumeitembars", true, b -> ForkQoL.consumeItemBars = b);
            table.checkPref("qol.liquidbardetails", true, b -> ForkQoL.liquidBarDetails = b);
            table.checkPref("qol.compactpowerdisplay", true, b -> ForkQoL.compactPowerDisplay = b);
            table.checkPref("qol.buildinghealthbarnumbers", true, b -> ForkQoL.buildingHealthBarNumbers = b);
            table.checkPref("qol.unititembar", true, b -> ForkQoL.unitItemBar = b);

            addQoLSection(table, "@setting.qol.section.snapshots");
            table.checkPref("qol.autosnapshots", true, b -> ForkQoL.autoSnapshots = b);
            table.sliderPref("qol.snapshotintervalmin", 3, 1, 15, 1, i -> {
                ForkQoL.snapshotIntervalMin = i;
                return i + "m";
            });
            table.sliderPref("qol.snapshotmaxcount", 15, 5, 30, 1, i -> {
                ForkQoL.snapshotMaxCount = i;
                return i + "";
            });
            table.sliderPref("qol.snapshotretentiondays", 14, 1, ForkQoL.SNAPSHOT_RETENTION_NEVER, 1, i -> {
                ForkQoL.snapshotRetentionDays = i;
                if(i >= ForkQoL.SNAPSHOT_RETENTION_NEVER) return Core.bundle.get("setting.qol.value.never", "Never");
                return Core.bundle.format(i == 1 ? "setting.qol.value.day" : "setting.qol.value.days", i);
            });
            table.checkPref("qol.gameoverforcedpause", true, b -> ForkQoL.gameOverForcedPause = b);
            if(!mobile){
                table.checkPref("qol.flashtaskbaronend", true, b -> ForkQoL.flashTaskbarOnEnd = b);
            }

            addQoLSection(table, "@setting.qol.section.chattranslate");
            table.checkPref("qol.chatautotranslate", false, b -> ForkQoL.chatAutoTranslate = b);
            table.checkPref("qol.chattranslateglossary", true, b -> ForkQoL.chatTranslateGlossary = b);
            table.pref(new SettingsTable.Setting("qol.chattranslatetarget"){
                @Override
                public void add(SettingsTable t){
                    Table row = new Table();
                    row.left();
                    row.add(title, Styles.outlineLabel).left().padRight(12f);
                    TextButton btn = row.button("", Styles.flatt, () -> {
                        BaseDialog dialog = new BaseDialog("@setting.qol.chattranslatetarget.title");
                        Table list = new Table();
                        list.margin(8f);
                        ScrollPane pane = new ScrollPane(list);
                        pane.setScrollingDisabled(true, false);

                        TextButton autoBtn = new TextButton("Auto (Game Language)", Styles.flatTogglet);
                        autoBtn.clicked(() -> {
                            ForkQoL.chatTranslateTarget = "auto";
                            Core.settings.put("qol.chattranslatetarget", "auto");
                            dialog.hide();
                        });
                        autoBtn.update(() -> autoBtn.setChecked("auto".equalsIgnoreCase(ForkQoL.chatTranslateTarget)));
                        list.add(autoBtn).size(360f, 44f).padBottom(4f).row();

                        for(ChatTranslator.LanguageOption lang : ChatTranslator.LANGUAGES){
                            TextButton lBtn = new TextButton(lang.displayName + " (" + lang.code + ")", Styles.flatTogglet);
                            lBtn.clicked(() -> {
                                ForkQoL.chatTranslateTarget = lang.code;
                                Core.settings.put("qol.chattranslatetarget", lang.code);
                                dialog.hide();
                            });
                            lBtn.update(() -> lBtn.setChecked(lang.code.equals(ForkQoL.chatTranslateTarget)));
                            list.add(lBtn).size(360f, 42f).padBottom(2f).row();
                        }

                        dialog.cont.add(pane).maxHeight(520f);
                        dialog.addCloseButton();
                        dialog.show();
                    }).minWidth(200f).height(38f).get();
                    btn.getLabel().setText(ChatTranslator.getTargetDisplayLabel());
                    btn.update(() -> btn.setText(ChatTranslator.getTargetDisplayLabel()));
                    addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).get());
                    t.row();
                }
            });
            table.pref(new SettingsTable.Setting("qol.chattranslateskiplangs"){
                @Override
                public void add(SettingsTable t){
                    Table row = new Table();
                    row.left();
                    row.add(title, Styles.outlineLabel).left().padRight(12f);
                    TextButton btn = row.button("", Styles.flatt, () -> {
                        BaseDialog dialog = new BaseDialog("@setting.qol.chattranslateskiplangs.title");
                        dialog.cont.add("[lightgray]Languages selected below will not be auto-translated.\nManual click-to-translate always works.[]").wrap().width(360f).padBottom(8f).row();
                        dialog.cont.button("Clear All", Icon.trash, Styles.flatt, () -> {
                            ForkQoL.saveChatTranslateSkipLangs(new Seq<>());
                        }).size(160f, 38f).padBottom(8f).row();

                        Table list = new Table();
                        list.margin(8f);
                        ScrollPane pane = new ScrollPane(list);
                        pane.setScrollingDisabled(true, false);

                        for(ChatTranslator.LanguageOption lang : ChatTranslator.LANGUAGES){
                            TextButton lBtn = new TextButton(lang.displayName + " (" + lang.code + ")", Styles.flatTogglet);
                            lBtn.clicked(() -> ForkQoL.toggleChatTranslateSkipLang(lang.code));
                            lBtn.update(() -> lBtn.setChecked(ForkQoL.isChatTranslateLangSkipped(lang.code)));
                            list.add(lBtn).size(360f, 42f).padBottom(2f).row();
                        }

                        dialog.cont.add(pane).maxHeight(460f);
                        dialog.addCloseButton();
                        dialog.show();
                    }).minWidth(200f).height(38f).get();
                    btn.update(() -> {
                        Seq<String> skipped = ForkQoL.getChatTranslateSkipLangs();
                        if(skipped.isEmpty()){
                            btn.setText("None");
                        }else if(skipped.size <= 3){
                            StringBuilder sb = new StringBuilder();
                            for(int i = 0; i < skipped.size; i++){
                                if(i > 0) sb.append(", ");
                                sb.append(ChatTranslator.getLanguageDisplayName(skipped.get(i)));
                            }
                            btn.setText(sb.toString());
                        }else{
                            btn.setText(skipped.size + " languages");
                        }
                    });
                    addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).get());
                    t.row();
                }
            });
            table.pref(new SettingsTable.Setting("qol.chattranslateemail"){
                @Override
                public void add(SettingsTable t){
                    Table row = new Table();
                    row.left();
                    row.add(title, Styles.outlineLabel).left().padRight(12f);
                    TextField field = new TextField(ForkQoL.chatTranslateEmail == null ? "" : ForkQoL.chatTranslateEmail);
                    field.setMessageText("Optional valid email (50k chars/day)");
                    field.changed(() -> {
                        String prev = ForkQoL.chatTranslateEmail == null ? "" : ForkQoL.chatTranslateEmail.trim();
                        String val = field.getText().trim();
                        ForkQoL.chatTranslateEmail = val;
                        Core.settings.put("qol.chattranslateemail", val);
                        if(!val.equals(prev) && val.contains("@")){
                            ChatTranslator.onEmailChanged();
                        }
                    });
                    row.add(field).width(240f).left();
                    addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(7f).get());
                    t.row();
                    t.add("@setting.qol.chattranslate.disclaimer", Styles.smallLabel)
                        .wrap().width(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(4f).padBottom(4f);
                    t.row();
                }
            });

            addQoLSection(table, "@setting.qol.section.mpstability");
            table.checkPref("qol.modquarantine", true, b -> {
                ForkQoL.modFaultQuarantine = b;
                if(b){
                    mindustry.mod.ModFaultQuarantine.wrapModEventListeners();
                }
            });
            table.pref(new SettingsTable.Setting("qol.modquarantine.view"){
                @Override
                public void add(SettingsTable t){
                    Table row = new Table();
                    row.left();
                    row.add(title, Styles.outlineLabel).left().padRight(12f);
                    TextButton btn = row.button("@modquarantine.open", Icon.warningSmall, Styles.flatt, () -> new ModQuarantineDialog().show())
                        .height(36f).padLeft(4f).padRight(8f).get();
                    btn.update(() -> {
                        int q = mindustry.mod.ModFaultQuarantine.quarantinedCount();
                        int tot = mindustry.mod.ModFaultQuarantine.totalRecordCount();
                        if(q > 0){
                            btn.setText("[scarlet]" + Core.bundle.format("modquarantine.open.count", q) + "[]");
                        }else if(tot > 0){
                            btn.setText("[accent]" + Core.bundle.format("modquarantine.open.count", tot) + "[]");
                        }else{
                            btn.setText(Core.bundle.get("modquarantine.open", "Inspect Faults"));
                        }
                    });
                    addDesc(t.add(row).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).left().padTop(5f).get());
                    t.row();
                }
            });

            table.pref(new SettingsTable.Setting(null){
                @Override
                public void add(SettingsTable t){
                    t.button("@setting.qol.reset", Icon.refresh, Styles.flatt, () -> {
                        ForkQoL.resetDefaults();
                        if(ui != null && ui.sidebarfrag != null){
                            ui.sidebarfrag.onDisabled();
                        }
                        t.rebuild();
                        sound.rebuild();
                        graphics.rebuild();
                        if(renderer != null && renderer.blocks != null && world != null && world.tiles != null && !state.isMenu()){
                            renderer.blocks.reload();
                        }
                        if(ui != null) ui.showInfoFade("@setting.qol.reset.done");
                    }).width(260f).height(46f).padTop(12f).padBottom(6f);
                    t.row();
                }
            });

            addQoLSection(table, "@setting.qol.section.iconstudio");
            table.pref(new SettingsTable.Setting(null){
                @Override
                public void add(SettingsTable t){
                    MindustrySBranding.buildInlineStudio(t);
                }
            });
        });
    }

    private static void addQoLSection(SettingsTable table, String heading){
        table.pref(new SettingsTable.Setting(null){
            @Override
            public void add(SettingsTable t){
                t.add(heading).color(mindustry.graphics.Pal.accent).left().padTop(14f).padBottom(3f);
                t.row();
                t.image().color(mindustry.graphics.Pal.accent).height(2f).growX().padBottom(6f);
                t.row();
            }
        });
    }

    public void exportData(Fi file) throws IOException{
        Seq<Fi> files = new Seq<>();
        files.add(Core.settings.getSettingsFile());
        files.addAll(customMapDirectory.list());
        files.addAll(saveDirectory.list());
        files.addAll(modDirectory.list());
        files.addAll(schematicDirectory.list());
        files.addAll(assetCacheDirectory.list()); //important for saves
        String base = Core.settings.getDataDirectory().path();

        //add directories
        for(Fi other : files.copy()){
            Fi parent = other.parent();
            while(!files.contains(parent) && !parent.equals(settings.getDataDirectory())){
                files.add(parent);
            }
        }

        try(OutputStream fos = file.write(false, 2048); ZipOutputStream zos = new ZipOutputStream(fos)){
            for(Fi add : files){
                String path = add.path().substring(base.length());
                if(add.isDirectory()) path += "/";
                //fix trailing / in path
                path = path.startsWith("/") ? path.substring(1) : path;
                zos.putNextEntry(new ZipEntry(path));
                if(!add.isDirectory()){
                    try(var stream = add.read()){
                        Streams.copy(stream, zos);
                    }
                }
                zos.closeEntry();
            }
        }
    }

    public void importData(Fi file){
        Fi dest = Core.files.local("zipdata.zip");
        file.copyTo(dest);
        Fi zipped = new ZipFi(dest);

        Fi base = Core.settings.getDataDirectory();
        if(!zipped.child("settings.bin").exists()){
            throw new IllegalArgumentException("Not valid save data.");
        }

        //delete old saves so they don't interfere
        saveDirectory.deleteDirectory();

        //clear old assets cache
        assetCacheDirectory.deleteDirectory();

        //purge existing tmp data, keep everything else
        tmpDirectory.deleteDirectory();

        //entries like '../x.jar' would be written outside the data directory
        zipped.walk(f -> {
            if(DataAsset.validPath(f.path())){
                Fi target = base.child(f.path());
                //delete in case of read-only file
                if(!target.isDirectory()) target.delete();
                f.copyTo(target);
            }
        });
        dest.delete();

        //clear old data
        settings.clear();
        //load data so it's saved on exit
        settings.load();
    }

    private void back(){
        rebuildMenu();
        prefs.clearChildren();
        prefs.add(menu);
    }

    private void visible(int index){
        prefs.clearChildren();

        Seq<Table> tables = new Seq<>();
        tables.addAll(game, graphics, sound, dev);
        for(var custom : categories){
            tables.add(custom.table);
        }

        prefs.add(tables.get(index));
    }

    @Override
    public void addCloseButton(){
        buttons.button("@back", Icon.left, () -> {
            if(prefs.getChildren().first() != menu){
                back();
            }else{
                hide();
            }
        }).size(210f, 64f);

        keyDown(key -> {
            if(key == KeyCode.escape || key == KeyCode.back){
                if(prefs.getChildren().first() != menu){
                    back();
                }else{
                    hide();
                }
            }
        });
    }

    public interface StringProcessor{
        String get(int i);
    }

    public static class SettingsCategory{
        public String name;
        public @Nullable Drawable icon;
        public Cons<SettingsTable> builder;
        public SettingsTable table;

        public SettingsCategory(String name, Drawable icon, Cons<SettingsTable> builder){
            this.name = name;
            this.icon = icon;
            this.builder = builder;

            table = new SettingsTable();
            builder.get(table);
        }
    }

    public static class SettingsTable extends Table{
        protected Seq<Setting> list = new Seq<>();

        public SettingsTable(){
            left();
        }

        public Seq<Setting> getSettings(){
            return list;
        }

        public void pref(Setting setting){
            list.add(setting);
            rebuild();
        }

        public SliderSetting sliderPref(String name, int def, int min, int max, StringProcessor s){
            return sliderPref(name, def, min, max, 1, s);
        }

        public SliderSetting sliderPref(String name, int def, int min, int max, int step, StringProcessor s){
            return sliderPref(name, def, min, max, step, s, null);
        }

        public SliderSetting sliderPref(String name, int def, int min, int max, StringProcessor s, Intc changed){
            return sliderPref(name, def, min, max, 1, s, changed);
        }

        public SliderSetting sliderPref(String name, int def, int min, int max, int step, StringProcessor s, Intc changed){
            SliderSetting res;
            list.add(res = new SliderSetting(name, def, min, max, step, s, changed));
            settings.defaults(name, def);
            rebuild();
            return res;
        }

        public void checkPref(String name, boolean def){
            list.add(new CheckSetting(name, def, null));
            settings.defaults(name, def);
            rebuild();
        }

        public void checkPref(String name, boolean def, Boolc changed){
            list.add(new CheckSetting(name, def, changed));
            settings.defaults(name, def);
            rebuild();
        }

        public void textPref(String name, String def){
            list.add(new TextSetting(name, def, null));
            settings.defaults(name, def);
            rebuild();
        }

        public void textPref(String name, String def, Cons<String> changed){
            list.add(new TextSetting(name, def, changed));
            settings.defaults(name, def);
            rebuild();
        }

        public void areaTextPref(String name, String def){
            list.add(new AreaTextSetting(name, def, null));
            settings.defaults(name, def);
            rebuild();
        }

        public void areaTextPref(String name, String def, Cons<String> changed){
            list.add(new AreaTextSetting(name, def, changed));
            settings.defaults(name, def);
            rebuild();
        }

        public void rebuild(){
            clearChildren();

            for(Setting setting : list){
                setting.add(this);
            }

            button(bundle.get("settings.reset", "Reset to Defaults"), () -> {
                for(Setting setting : list){
                    if(setting.name == null || setting.title == null) continue;
                    settings.remove(setting.name);
                }
                rebuild();
            }).margin(14).width(240f).pad(6);
        }

        public abstract static class Setting{
            public String name;
            public String title;
            public @Nullable String description;

            public Setting(String name){
                this.name = name;
                String winkey = "setting." + name + ".name.windows";
                title = OS.isWindows && bundle.has(winkey) ? bundle.get(winkey) : bundle.get("setting." + name + ".name", name);
                description = bundle.getOrNull("setting." + name + ".description");
            }

            public abstract void add(SettingsTable table);

            public void addDesc(Element elem){
                ui.addDescTooltip(elem, description);
            }
        }

        public static class CheckSetting extends Setting{
            boolean def;
            Boolc changed;

            public CheckSetting(String name, boolean def, Boolc changed){
                super(name);
                this.def = def;
                this.changed = changed;
            }

            @Override
            public void add(SettingsTable table){
                Table box = Elems.check(title, () -> settings.getBool(name), value -> {
                    settings.put(name, value);
                    if(changed != null){
                        changed.get(value);
                    }
                });

                addDesc(table.add(box).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().height(45f).left().padTop(7f).get());
                table.row();
            }
        }

        public static class SliderSetting extends Setting{
            int def, min, max, step;
            StringProcessor sp;
            Intc changed;

            public SliderSetting(String name, int def, int min, int max, int step, StringProcessor s, Intc changed){
                super(name);
                this.def = def;
                this.min = min;
                this.max = max;
                this.step = step;
                this.sp = s;
                this.changed = changed;
            }

            @Override
            public void add(SettingsTable table){
                Slider slider = new Slider(min, max, step, false);

                slider.setValue(settings.getInt(name));

                Label value = new Label("", Styles.outlineLabel);
                Table content = new Table();
                content.add(title, Styles.outlineLabel).left().growX().wrap();
                content.add(value).padLeft(10f).right();
                content.margin(3f, 33f, 3f, 33f);
                content.touchable = Touchable.disabled;

                slider.changed(() -> {
                    settings.put(name, (int)slider.getValue());
                    value.setText(sp.get((int)slider.getValue()));
                    if(changed != null) changed.get((int)slider.getValue());
                });

                slider.change();

                addDesc(table.stack(slider, content).width(Math.min(Core.graphics.getWidth() / 1.2f / Scl.scl(1f), 500f)).left().padTop(4f).get());
                table.row();
            }
        }

        public static class TextSetting extends Setting{
            String def;
            Cons<String> changed;

            public TextSetting(String name, String def, Cons<String> changed){
                super(name);
                this.def = def;
                this.changed = changed;
            }

            @Override
            public void add(SettingsTable table){
                TextField field = new TextField();

                field.update(() -> field.setText(settings.getString(name)));

                field.changed(() -> {
                    settings.put(name, field.getText());
                    if(changed != null){
                        changed.get(field.getText());
                    }
                });

                Table prefTable = table.table().left().padTop(3f).get();
                prefTable.add(field);
                prefTable.label(() -> title);
                addDesc(prefTable);
                table.row();
            }
        }

        public static class AreaTextSetting extends TextSetting{
            public AreaTextSetting(String name, String def, Cons<String> changed){
                super(name, def, changed);
            }

            @Override
            public void add(SettingsTable table){
                TextArea area = new TextArea("");
                area.setPrefRows(5);

                area.update(() -> {
                    area.setText(settings.getString(name));
                    area.setWidth(table.getWidth());
                });

                area.changed(() -> {
                    settings.put(name, area.getText());
                    if(changed != null){
                        changed.get(area.getText());
                    }
                });

                addDesc(table.label(() -> title).left().padTop(3f).get());
                table.row().add(area).left();
                table.row();
            }
        }
    }
}
