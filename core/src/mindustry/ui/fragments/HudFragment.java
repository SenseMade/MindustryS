package mindustry.ui.fragments;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.actions.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.ImageButton.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import arc.util.pooling.*;
import mindustry.*;
import mindustry.annotations.Annotations.*;
import mindustry.content.*;
import mindustry.core.GameState.*;
import mindustry.core.*;
import mindustry.ctype.*;
import mindustry.entities.abilities.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.net.Packets.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.meta.*;

import static mindustry.Vars.*;
import static mindustry.gen.Tex.*;

public class HudFragment{
    private static final float dsize = 65f, pauseHeight = 36f;

    public PlacementFragment blockfrag = new PlacementFragment();
    public CoreItemsDisplay coreItems = new CoreItemsDisplay();
    public boolean shown = true;

    private ImageButton flip;

    private String hudText = "";
    private boolean showHudText;

    private Table lastUnlockTable;
    private Table lastUnlockLayout;
    private long lastToast;
    private float pauseDisableDur;

    private Seq<Block> blocksOut = new Seq<>();
    private Table hudLabel;
    private Table wavesMainTable;
    private Table statusBarTable;
    private @Nullable Cell<ImageButton> skipBtnCell;
    private float currentStatusRightWidth = -1f;
    private float pendingSmallerRightWidth = -1f;
    private float rightWidthShrinkTimer = 0f;
    private float lastAppliedRightWidth = -1f;
    private boolean lastStatusHasRightText = true;
    private boolean lastStatusCanSkip = true;
    private float lastHudExtWidth = 0f;
    private boolean lastHudStraightBottom = false;
    private @Nullable ImageButtonStyle skipBtnStyle;
    private @Nullable Drawable squareStatusBg;
    private @Nullable Drawable squareSkipUp, squareSkipOver, squareSkipDown, squareSkipDisabled;
    private float coreAttackTime;

    private static ObjectSet<String> favoriteBlocks = new ObjectSet<>();
    private static String lastFavorited = null;

    private void addBlockSelection(Table cont){
        Table blockSelection = new Table();
        var pane = new ScrollPane(blockSelection, Styles.smallPane);
        pane.setFadeScrollBars(false);
        Planet[] last = {state.rules.planet};
        pane.update(() -> {
            if(pane.hasScroll()){
                Element result = Core.scene.getHoverElement();
                if(result == null || !result.isDescendantOf(pane)){
                    Core.scene.setScrollFocus(null);
                }
            }

            if(state.rules.planet != last[0]){
                last[0] = state.rules.planet;
                rebuildBlockSelection(blockSelection, "");
            }
        });

        Table[] configTable = {null};
        Block[] lastBlock = {null};

        cont.table(search -> {
            search.image(Icon.zoom).padRight(8);
            search.field("", text -> rebuildBlockSelection(blockSelection, text)).growX()
            .name("editor/search").maxTextLength(maxNameLength).get().setMessageText("@players.search");
        }).growX().pad(-2).padLeft(6f);
        cont.row();
        cont.collapser(t -> {
            configTable[0] = t;
        }, () -> control.input.block != null && control.input.block.editorConfigurable).with(c -> c.setEnforceMinSize(true)).update(col -> {

            if(lastBlock[0] != control.input.block){
                configTable[0].clear();
                if(control.input.block != null){
                    control.input.block.buildEditorConfig(configTable[0]);
                    col.invalidateHierarchy();
                }
                lastBlock[0] = control.input.block;
            }
        }).growX().row();
        cont.add(pane).expandY().top().left();

        rebuildBlockSelection(blockSelection, "");
    }

    private static void loadFavorites(){
        favoriteBlocks = Core.settings.getJson("editor-block-favorites", ObjectSet.class, String.class, ObjectSet::new);
    }

    private static void saveFavorites(){
        Core.settings.putJson("editor-block-favorites", String.class, favoriteBlocks);
    }

    private static boolean isFavorite(Block block){
        return favoriteBlocks.contains(block.name);
    }

    private static void toggleFavorite(Block block){
        boolean isFav = favoriteBlocks.contains(block.name);
        if(isFav){
            favoriteBlocks.remove(block.name);
            Sounds.uiFavorite.play(0.35f, 0.67f, 0f);
        }else{
            favoriteBlocks.add(block.name);
            lastFavorited = block.name;
            Sounds.uiFavorite.play(0.6f, 2.0f, 0f);
        }
        saveFavorites();
    }

    private void rebuildBlockSelection(Table blockSelection, String searchText){
        blockSelection.clear();

        blocksOut.clear();
        // Favorites first
        for(Block block : Vars.content.blocks()){
            if(isFavorite(block)){
                blocksOut.add(block);
            }
        }

        for(Block block : Vars.content.blocks()){
            if(!isFavorite(block)){
                blocksOut.add(block);
            }
        }
        blocksOut.sort((b1, b2) -> {
            // These two block should stay at the top
            if(b1 == Blocks.removeOre || b1 == Blocks.removeWall) return -1;
            if(b2 == Blocks.removeOre || b2 == Blocks.removeWall) return 1;
            int fav = Boolean.compare(isFavorite(b2), isFavorite(b1));
            if(fav != 0) return fav;
            int synth = Boolean.compare(b1.synthetic(), b2.synthetic());
            if(synth != 0) return synth;
            int ore = Boolean.compare(b1 instanceof OverlayFloor && b1 != Blocks.removeOre, b2 instanceof OverlayFloor && b2 != Blocks.removeOre);
            if(ore != 0) return ore;
            return Integer.compare(b1.id, b2.id);
        });

        int i = 0;

        for(Block block : blocksOut){
            TextureRegion region = block.uiIcon;

            if(!Core.atlas.isFound(region)
            || (!block.inEditor && !(block instanceof RemoveWall) && !(block instanceof RemoveOre))
            || !block.isOnPlanet(state.rules.planet)
            || block.buildVisibility == BuildVisibility.debugOnly
            || (!searchText.isEmpty() && !(block == Blocks.removeOre || block == Blocks.removeWall) && !block.localizedName.toLowerCase().contains(searchText.trim().replaceAll(" +", " ").toLowerCase()))
            ) continue;

            ImageButton button = new ImageButton(Tex.whiteui, Styles.clearNoneTogglei);
            button.getStyle().imageUp = new TextureRegionDrawable(region);
            button.clicked(() -> control.input.block = block);
            // Pc input for favorites
            button.clicked(KeyCode.mouseRight, () -> {
                if(block == Blocks.removeOre || block == Blocks.removeWall) return;
                toggleFavorite(block);
                rebuildBlockSelection(blockSelection, searchText);
                control.input.block = block;
            });
            // Mobile double-click for favorites
            button.addListener(new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    if(mobile && getTapCount() == 2){
                        if(block == Blocks.removeOre || block == Blocks.removeWall) return;
                        toggleFavorite(block);
                        rebuildBlockSelection(blockSelection, searchText);
                        control.input.block = block;
                    }
                }
            });
            button.resizeImage(8 * 4f);
            button.update(() -> button.setChecked(control.input.block == block));

            Stack stack = new Stack();
            stack.add(button);
            if(isFavorite(block)){
                Image favIcon = new Image(Icon.star);
                favIcon.setColor(Color.gold);
                favIcon.setOrigin(Align.center);

                if(block.name.equals(lastFavorited)){
                    favIcon.color.a = 0f;
                    favIcon.setScale(0f);
                    favIcon.addAction(Actions.parallel(
                        Actions.scaleTo(0.7f, 0.7f, 0.2f),
                        Actions.alpha(1f, 0.2f),
                        Actions.run(() -> lastFavorited = null)
                    ));
                }else{
                    favIcon.setScale(0.7f);
                }

                Table overlay = new Table().align(Align.topRight);
                overlay.touchable = Touchable.disabled;
                overlay.add(favIcon).size(2f).pad(12f);

                stack.add(overlay);
            }
            blockSelection.add(stack).size(48f).tooltip(block.localizedName);

            if(++i % 6 == 0){
                blockSelection.row();
            }
        }

        if(i == 0){
            blockSelection.add("@none.found").padLeft(54f).padTop(10f);
        }
    }

    public void build(Group parent){
        loadFavorites();
        //warn about guardian/boss waves
        Events.on(WaveEvent.class, e -> {
            int max = 10;
            int winWave = state.rules.winWave > 0 ? state.rules.winWave : Integer.MAX_VALUE;
            outer:
            for(int i = state.wave - 1; i <= Math.min(state.wave + max, winWave - 2); i++){
                for(SpawnGroup group : state.rules.spawns){
                    if(group.effect == StatusEffects.boss && group.getSpawned(i) > 0){
                        int diff = (i + 2) - state.wave;

                        //increments at which to warn about incoming guardian
                        if(diff == 1 || diff == 2 || diff == 5 || diff == 10){
                            showToast(Icon.warning, group.type.emoji() + " " + Core.bundle.format("wave.guardianwarn" + (diff == 1 ? ".one" : ""), diff));
                        }

                        break outer;
                    }
                }
            }
        });

        Events.on(SectorCaptureEvent.class, e -> {
            if(e.sector.isBeingPlayed()){
                ui.announce("@sector.capture.current", 5f);
            }else{
                showToast(Core.bundle.format("sector.capture", e.sector.name()));
            }
        });

        Events.on(SectorLoseEvent.class, e -> {
            showToast(Icon.warning, Core.bundle.format("sector.lost", e.sector.name()));
        });

        Events.on(SectorInvasionEvent.class, e -> {
            showToast(Icon.warning, Core.bundle.format("sector.attacked", e.sector.name()));
        });

        Events.on(ResetEvent.class, e -> {
            coreItems.resetUsed();
            coreItems.clear();
            if(hudLabel != null){
                hudLabel.color.a = 0f;
            }
            showHudText = false;
        });

        //paused table
        parent.fill(t -> {
            float sidePad = dsize * 5 + 4f;
            t.name = "paused";
            t.top().visible(() -> state.isPaused() && shown() && !netServer.isWaitingForPlayers() && !(mobile && Core.graphics.isPortrait())).touchable = Touchable.disabled;
            t.table(Styles.black6, top -> {
                top.label(() -> state.gameOver ? (state.isCampaign() ? "@sector.curlost" : "@gameover.paused") : "@paused")
                .style(Styles.outlineLabel).pad(8f);
                top.spacerX(() -> sidePad + Core.scene.marginLeft - Core.scene.marginRight);
            }).height(pauseHeight).growX()
            .padLeft(sidePad);
        });

        //pause disabled table
        parent.fill(t -> {
            t.name = "pause-disabled";
            t.top().visible(() -> pauseDisableDur > 0f && shown() && !mobile && !netServer.isWaitingForPlayers() && !state.isPaused() && !(state.gameOver && state.isCampaign())).touchable = Touchable.disabled;
            t.update(() -> {
                t.color.a = t.color.a > 0f && pauseDisableDur > 0f ? t.color.a - Time.delta / pauseDisableDur : 1f;
                if(t.color.a <= 0f){
                    pauseDisableDur = 0f;
                }
            });
            t.table(Styles.black6, top -> top.label(() -> "@pause.disabled").style(Styles.outlineLabel).pad(8f)).height(pauseHeight).growX();
        });

        //left/right gutter areas
        parent.fill((x, y, w, h) -> {
            x = 0f;
            y = 0f;
            w = Core.graphics.getWidth();
            h = Core.graphics.getHeight();
            Draw.color();
            if(Core.scene.marginLeft > 0){
                paneRight.draw(x, y, Core.scene.marginLeft, h);
            }

            if(Core.scene.marginRight > 0){
                paneLeft.draw(x + w - Core.scene.marginRight, y, Core.scene.marginRight, h);
            }
        });

        //"waiting for players"
        parent.fill(t -> {
            t.name = "waiting";
            t.visible(() -> netServer.isWaitingForPlayers() && state.isPaused() && shown()).touchable = Touchable.disabled;
            t.table(Styles.black6, top -> top.add("@waiting.players").style(Styles.outlineLabel).pad(18f));
        });

        //minimap + position (+ fps/ping to its left)
        parent.fill(t -> {
            t.name = "minimap/position";
            t.touchable = Touchable.childrenOnly;
            t.visible(() -> shown() && (Core.settings.getBool("minimap") || Core.settings.getBool("fps")));
            t.top().right();

            boolean[] lastMinimap = {Core.settings.getBool("minimap")};

            //fps display (left of minimap, left-aligned, buffered width to avoid shaking)
            final Label[] perfLabels = new Label[6];
            final Cell<Table> fpsCell = t.table(info -> {
                info.name = "fps/ping";
                info.touchable = Touchable.disabled;
                info.top().left().margin(4f, 4f, 4f, 2f).visible(() -> Core.settings.getBool("fps") && shown());
                IntFormat fps = new IntFormat("fps");
                IntFormat simTps = new IntFormat("tps");

                // 0: version
                perfLabels[0] = info.label(Version::mdtsLabel).left().style(Styles.outlineLabel).color(Pal.accent).name("mdts-version").get();
                info.row();

                // 1: fps
                perfLabels[1] = info.label(() -> fps.get(Core.graphics.getFramesPerSecond())).left().style(Styles.outlineLabel).name("fps").get();
                info.row();

                // 2: sim tps (only when simulation tick cap is active in singleplayer/sandbox)
                info.collapser(tpsRow -> {
                    tpsRow.left();
                    perfLabels[2] = tpsRow.label(() -> {
                        int curTps = logic != null ? logic.tickPacer.measuredTps() : 60;
                        return simTps.get(curTps);
                    }).left().style(Styles.outlineLabel).name("sim-tps").get();
                }, false, () -> logic != null && logic.tickPacer.isCapped() && !net.active()).left().row();

                // 3: server tps (MP only, plain white)
                info.collapser(srvTpsRow -> {
                    srvTpsRow.left();
                    perfLabels[3] = srvTpsRow.label(() -> mindustry.net.NetTelemetry.formatCompactTpsHud(state.serverTps)).left().style(Styles.outlineLabel).name("tps").get();
                }, false, net::client).left().row();

                // 4: ping (MP only, plain white)
                info.collapser(pingRow -> {
                    pingRow.left();
                    perfLabels[4] = pingRow.label(() -> mindustry.net.NetTelemetry.formatCompactPingHud(netClient.getPing())).left().style(Styles.outlineLabel).name("ping").get();
                }, false, net::client).left().row();

                // 5: telemetry (MP only, own compact row when jitter/loss is notable, plain white)
                info.collapser(telRow -> {
                    telRow.left();
                    perfLabels[5] = telRow.label(mindustry.net.NetTelemetry::formatTelemetryRowHud).left().style(Styles.outlineLabel).name("telemetry").get();
                }, false, () -> net.client() && mindustry.net.NetTelemetry.hasNotableTelemetry()).left().row();
            }).top().left().width(60f).padRight(2f);

            float[] perfWidth = {0f};
            float[] perfBufState = {-1f, 0f};
            float[] perfCheckTimer = {1f};
            t.update(() -> {
                boolean m = Core.settings.getBool("minimap");
                if(m != lastMinimap[0]){
                    lastMinimap[0] = m;
                    t.invalidateHierarchy();
                }
                if(Core.settings.getBool("fps") && shown()){
                    perfCheckTimer[0] += Time.delta / 60f;
                    if(perfWidth[0] > 0f && perfCheckTimer[0] < 0.15f) return;
                    float dt = perfCheckTimer[0];
                    perfCheckTimer[0] = 0f;
                    float maxLblW = 0f;
                    boolean showSimTps = logic != null && logic.tickPacer.isCapped() && !net.active();
                    boolean isMp = net.client();
                    boolean showTelemetry = isMp && mindustry.net.NetTelemetry.hasNotableTelemetry();
                    for(int i = 0; i < perfLabels.length; i++){
                        Label l = perfLabels[i];
                        boolean active = switch(i){
                            case 0, 1 -> true;
                            case 2 -> showSimTps;
                            case 3, 4 -> isMp;
                            case 5 -> showTelemetry;
                            default -> false;
                        };
                        if(l != null && active){
                            float pw = l.getPrefWidth();
                            if(pw > maxLblW) maxLblW = pw;
                        }
                    }
                    float scl = Math.max(0.01f, Scl.scl(1f));
                    float maxLblUnscaled = maxLblW / scl;
                    float nextW = stepBufferedWidth(perfWidth[0], maxLblUnscaled + 6f, 8f, 0f, 2.5f, dt, perfBufState);
                    if(Math.abs(nextW - perfWidth[0]) > 0.5f){
                        perfWidth[0] = nextW;
                        fpsCell.width(nextW);
                        t.invalidateHierarchy();
                    }
                }
            });

            Table minimapCol = new Table(){
                @Override
                public float getPrefWidth(){
                    return Core.settings.getBool("minimap") ? super.getPrefWidth() : 0f;
                }

                @Override
                public float getPrefHeight(){
                    return Core.settings.getBool("minimap") ? super.getPrefHeight() : 0f;
                }
            };
            minimapCol.top().right();
            minimapCol.visible(() -> Core.settings.getBool("minimap"));
            //minimap
            minimapCol.add(new Minimap()).name("minimap");
            minimapCol.row();
            //position
            minimapCol.label(() ->
                (Core.settings.getBool("position") ? player.tileX() + "," + player.tileY() + "\n" : "") +
                (Core.settings.getBool("mouseposition") ? "[lightgray]" + World.toTile(Core.input.mouseWorldX()) + "," + World.toTile(Core.input.mouseWorldY()) : ""))
            .visible(() -> Core.settings.getBool("position") || Core.settings.getBool("mouseposition"))
            .touchable(Touchable.disabled)
            .style(Styles.outlineLabel)
            .name("position");
            t.add(minimapCol).top().right();
        });

        ui.hints.build(parent);

        //menu at top left
        parent.fill(cont -> {
            cont.name = "overlaymarker";
            cont.top().left();

            if(mobile){
                //for better inset visuals
                cont.rect((x, y, w, h) -> {
                    if(Core.scene.marginTop > 0){
                        Draw.color();
                        Tex.paneRight.draw(x, y, w, Core.scene.marginTop);
                    }
                }).fillX().row();

                //paused in portrait mode
                cont.label(() -> state.gameOver ? (state.isCampaign() ? "@sector.curlost" : "@gameover.paused") : "@paused")
                .style(Styles.outlineLabel)
                .labelAlign(Align.center)
                .visible(() -> state.isPaused() && shown && !netServer.isWaitingForPlayers() && Core.graphics.isPortrait())
                .touchable(Touchable.disabled).height(20f).padTop(-40f).fillX();

                cont.row();

                cont.table(select -> {
                    select.name = "mobile buttons";
                    select.left();
                    select.defaults().size(dsize).left();
                    select.background(Styles.black6);

                    ImageButtonStyle style = Styles.clearNonei;

                    select.button(Icon.menu, style, ui.paused::show).name("menu");
                    flip = select.button(Icon.upOpen, style, () -> {
                        if(Core.settings.getBool("console")){
                            ui.consolefrag.toggleMobile();
                        }else{
                            toggleMenus();
                        }
                    }).update(i -> {
                        if(Core.settings.getBool("console")){
                            i.getStyle().imageUp = Icon.terminal;
                            shown = true; //force shown when console is enabled, because there is no other way to show/hide
                        }else{
                            i.getStyle().imageUp = shown ? Icon.downOpen : Icon.upOpen;
                        }
                    }).get();
                    flip.name = "flip";

                    select.button(Icon.paste, style, ui.schematics::show)
                    .name("schematics");

                    select.button(Icon.pause, style, () -> {
                        if(net.active()){
                            ui.listfrag.toggle();
                        }else if(!state.rules.pauseDisabled){
                            state.set(state.isPaused() ? State.playing : State.paused);
                        }
                    }).name("pause").update(i -> {
                        if(net.active()){
                            i.setDisabled(false);
                            i.getStyle().imageUp = Icon.players;
                        }else{
                            i.setDisabled(state.rules.pauseDisabled || ForkQoL.isForcedPauseGameOver());
                            i.getStyle().imageUp = state.isPaused() ? Icon.play : Icon.pause;
                        }
                    });

                    select.button(Icon.chat, style,() -> {
                        if(net.active() && mobile){
                            if(ui.chatfrag.shown()){
                                ui.chatfrag.hide();
                            }else{
                                ui.chatfrag.toggle();
                            }
                        }else if(state.isCampaign()){
                            ui.research.show();
                        }else{
                            ui.database.show();
                        }
                    }).name("chat").update(i -> {
                        if(net.active() && mobile){
                            i.getStyle().imageUp = Icon.chat;
                        }else if(state.isCampaign()){
                            i.getStyle().imageUp = Icon.tree;
                        }else{
                            i.getStyle().imageUp = Icon.book;
                        }
                    });

                    select.image().color(Pal.gray).width(4f).fillY();
                    //there is no back button on iOS, so the menu has to be shown at all times.
                }).visible(() -> OS.isIos || !control.input.logicHideHud);

                cont.row();
                cont.image().height(4f).color(Pal.gray).fillX();
                cont.row();
            }

            cont.update(() -> {
                if(Core.input.keyTap(Binding.toggleMenus) && !ui.chatfrag.shown() && !Core.scene.hasDialog() && !Core.scene.hasField()){
                    Core.settings.getBoolOnce("ui-hidden", () -> {
                        ui.announce(Core.bundle.format("showui",  Binding.toggleMenus.value.key.toString(), 11));
                    });
                    toggleMenus();
                }

                if(Core.input.keyTap(Binding.skipWave) && canSkipWave() && !Core.scene.hasDialog() && !Core.scene.hasField()){
                    if(net.client() && player.admin){
                        Call.adminRequest(player, AdminAction.wave, null);
                    }else{
                        logic.skipWave();
                    }
                }
            });

            Table wavesMain, editorMain;

            cont.stack(wavesMain = new Table(), editorMain = new Table(), new Element(){
                //this may seem insane, but adding an empty element of a specific height to this stack fixes layout issues on mobile.

                {
                    visible = false;
                    touchable = Touchable.disabled;
                }

                @Override
                public float getPrefHeight(){
                    return Scl.scl(123f);
                }
            }).name("waves/editor");

            wavesMainTable = wavesMain;
            wavesMain.visible(() -> shown() && !state.isEditor());
            wavesMain.top().left().name = "waves";

            statusBarTable = wavesMain.table(s -> {
                s.left();
                //wave info button with text
                s.add(makeStatusTable()).growY().left().name("status");

                var rightStyle = new ImageButtonStyle(){{
                    over = buttonRightOver;
                    down = buttonRightDown;
                    up = buttonRight;
                    disabled = buttonRightDisabled;
                    imageDisabledColor = Color.clear;
                    imageUpColor = Color.white;
                }};
                skipBtnStyle = rightStyle;
                squareStatusBg = makeSquareHudDrawable(Pal.gray, false);
                squareSkipUp = makeSquareHudDrawable(Pal.gray, true);
                squareSkipOver = makeSquareHudDrawable(Pal.accent, true);
                squareSkipDown = makeSquareHudDrawable(Color.white, true);
                squareSkipDisabled = makeSquareHudDrawable(Pal.gray, false);

                //table with button to skip wave
                ImageButton skipBtn = new ImageButton(Icon.play, rightStyle){
                    @Override public float getPrefWidth(){ return visible ? super.getPrefWidth() : 0f; }
                    @Override public float getMinWidth(){ return visible ? super.getMinWidth() : 0f; }
                };
                skipBtn.resizeImage(30f);
                skipBtn.clicked(() -> {
                    if(net.client() && player.admin){
                        Call.adminRequest(player, AdminAction.wave, null);
                    }else{
                        logic.skipWave();
                    }
                });
                skipBtnCell = s.add(skipBtn).growY().right().width(40f).disabled(b -> !canSkipWave()).name("skip");
                skipBtnCell.get().toBack();
            }).left().name("statustable").get();

            wavesMain.row();

            addInfoTable(wavesMain.table().left().get());
            wavesMain.row();

            editorMain.name = "editor";
            editorMain.table(Tex.buttonEdge4, t -> {
                t.name = "teams";

                t.top().table(teams -> {
                    teams.left();
                    for(Team team : Team.baseTeams){
                        ImageButton button = teams.button(Tex.whiteui, Styles.clearNoneTogglei, 33f, () -> Call.setPlayerTeamEditor(player, team))
                        .size(45f).margin(6f).get();
                        button.getImageCell().grow();
                        button.getStyle().imageUpColor = team.color;
                        button.update(() -> button.setChecked(player.team() == team));
                    }

                    teams.button(Icon.downOpen, Styles.emptyi, () -> Core.settings.put("editor-blocks-shown", !Core.settings.getBool("editor-blocks-shown")))
                    .size(45f).update(m -> m.getStyle().imageUp = (Core.settings.getBool("editor-blocks-shown") ? Icon.upOpen : Icon.downOpen));
                }).top().left().row();

                t.collapser(this::addBlockSelection, () -> Core.settings.getBool("editor-blocks-shown"));

            }).width(dsize * 5 + 4f).top();
            if(mobile){
                editorMain.row().spacerY(() -> {
                    if(control.input instanceof MobileInput mob && Core.settings.getBool("editor-blocks-shown")){
                        if(Core.graphics.isPortrait()) return Core.graphics.getHeight() / 2f / Scl.scl(1f);
                        if(mob.hasSchematic()) return 156f;
                        if(mob.showCancel()) return 50f;
                    }
                    return 0f;
                });
            }

            editorMain.row().add().growY();
            editorMain.visible(() -> shown() && state.isEditor());
        });

        //core info
        parent.fill(t -> {
            t.top();

            if(Core.settings.getBool("macnotch") ){
                t.margin(macNotchHeight);
            }

            t.visible(this::shown);

            t.name = "coreinfo";

            t.collapser(v -> v.add().height(pauseHeight), () -> !netServer.isWaitingForPlayers() && (state.isPaused() || pauseDisableDur > 0f)).row();

            t.table(c -> {
                //core items
                c.top().collapser(coreItems, () -> Core.settings.getBool("coreitems") && !mobile && shown()).fillX().row();

                float notifDuration = 240f;

                Events.run(Trigger.teamCoreDamage, () -> coreAttackTime = notifDuration);
                Events.on(ResetEvent.class, e -> {
                    coreAttackTime = 0f;
                });

                //'core is under attack' table
                c.collapser(top -> top.background(Styles.black6).add("@coreattack").pad(8)
                .with(co -> {
                    co.tapped(() -> {
                        if(control.lastDamagedCore != null){
                            control.input.panCamera(Tmp.v1.set(control.lastDamagedCore));
                        }
                    });
                    co.addListener(new HandCursorListener());
                })
                .update(label -> label.color.set(Color.orange).lerp(Color.scarlet, Mathf.absin(Time.time, 2f, 1f))), true,
                () -> {
                    if(state.isMenu() || !player.team().data().hasCore()){
                        coreAttackTime = 0f;
                        return false;
                    }
                    if(!shown() || state.isPaused()) return false;

                    return (coreAttackTime -= Time.delta) > 0;
                })
                .touchable(Touchable.disabled)
                .fillX().row();
            }).row();

            var bossb = new StringBuilder();
            var bossText = Core.bundle.get("guardian");
            int maxBosses = 6;

            t.table(v -> v.margin(10f)
            .add(new Bar(() -> {
                bossb.setLength(0);
                for(int i = 0; i < Math.min(state.teams.bosses.size, maxBosses); i++){
                    bossb.append(state.teams.bosses.get(i).type.emoji());
                }
                if(state.teams.bosses.size > maxBosses){
                    bossb.append("[accent]+[]");
                }
                bossb.append(" ");
                bossb.append(bossText);
                return bossb;
            }, () -> Pal.health, () -> {
                if(state.boss() == null) return 0f;
                float max = 0f, val = 0f;
                for(var boss : state.teams.bosses){
                    max += boss.maxHealth;
                    val += boss.health;
                }
                return max == 0f ? 0f : val / max;
            }).blink(Color.white).outline(new Color(0, 0, 0, 0.6f), 7f)).grow())
            .fillX().width(320f).height(60f).name("boss").visible(() -> state.rules.waves && state.boss() != null && !(mobile && Core.graphics.isPortrait())).padTop(7).row();

            t.table(Styles.black3, p -> p.margin(4).label(() -> hudText).style(Styles.outlineLabel)).touchable(Touchable.disabled).with(p -> hudLabel = p)
                .with(p -> p.visible(() -> (p.color.a = Mathf.lerpDelta(p.color.a, Mathf.num(showHudText), 0.2f)) >= 0.001f));
        });

        //spawner warning
        parent.fill(t -> {
            t.name = "nearpoint";
            t.touchable = Touchable.disabled;
            t.table(Styles.black6, c -> c.add("@nearpoint")
            .update(l -> l.setColor(Tmp.c1.set(Color.white).lerp(Color.scarlet, Mathf.absin(Time.time, 10f, 1f))))
            .labelAlign(Align.center, Align.center))
            .margin(6).update(u -> u.color.a = Mathf.lerpDelta(u.color.a, Mathf.num(spawner.playerNear()), 0.1f)).get().color.a = 0f;
        });

        //'saving' indicator
        parent.fill(t -> {
            t.name = "saving";
            t.bottom().visible(() -> control.saves.isSaving());
            t.add("@saving").style(Styles.outlineLabel);
        });

        //TODO DEBUG: rate table
        if(false)
            parent.fill(t -> {
                t.bottom().left();
                t.table(Styles.black6, c -> {
                    Bits used = new Bits(content.items().size);

                    Runnable rebuild = () -> {
                        c.clearChildren();

                        for(Item item : content.items()){
                            if(state.rules.sector != null && state.rules.sector.info.getExport(item) >= 1){
                                c.image(item.uiIcon);
                                c.label(() -> (int)state.rules.sector.info.getExport(item) + " /s").color(Color.lightGray);
                                c.row();
                            }
                        }
                    };

                    c.update(() -> {
                        boolean wrong = false;
                        for(Item item : content.items()){
                            boolean has = state.rules.sector != null && state.rules.sector.info.getExport(item) >= 1;
                            if(used.get(item.id) != has){
                                used.set(item.id, has);
                                wrong = true;
                            }
                        }
                        if(wrong){
                            rebuild.run();
                        }
                    });
                }).visible(() -> state.isCampaign() && content.items().contains(i -> state.rules.sector != null && state.rules.sector.info.getExport(i) > 0));
            });

        blockfrag.build(parent);
    }

    @Remote(targets = Loc.both, forward = true, called = Loc.both)
    public static void setPlayerTeamEditor(Player player, Team team){
        if(state.isEditor() && player != null){
            player.team(team);
        }
    }

    public void setHudText(String text){
        showHudText = true;
        hudText = text;
    }

    public void toggleHudText(boolean shown){
        showHudText = shown;
    }

    private void scheduleToast(Runnable run){
        long duration = (int)(3.5 * 1000);
        long since = Time.timeSinceMillis(lastToast);
        if(since > duration){
            lastToast = Time.millis();
            run.run();
        }else{
            Time.runTask((duration - since) / 1000f * 60f, run);
            lastToast += duration;
        }
    }

    public boolean hasToast(){
        return Time.timeSinceMillis(lastToast) < 3.5f * 1000f;
    }

    public void showToast(String text){
        showToast(Icon.ok, text);
    }

    public void showToast(Drawable icon, String text){
        showToast(icon, -1, text);
    }

    public void showToast(Drawable icon, float size, String text){
        if(state.isMenu()) return;

        scheduleToast(() -> {
            Sounds.uiNotify.play();

            Table table = new Table(Tex.button);
            table.update(() -> {
                if(state.isMenu() || !ui.hudfrag.shown()){
                    table.remove();
                }
            });
            table.margin(12);
            var cell = table.image(icon).pad(3);
            if(size > 0) cell.size(size);
            table.add(text).wrap().width(280f).get().setAlignment(Align.center, Align.center);
            table.pack();

            //create container table which will align and move
            Table container = Core.scene.table();
            container.name = "__toast__";
            container.top().add(table);
            container.setTranslation(0, table.getPrefHeight());
            container.actions(Actions.translateBy(0, -table.getPrefHeight(), 1f, Interp.fade), Actions.delay(2.5f),
            //nesting actions() calls is necessary so the right prefHeight() is used
            Actions.run(() -> container.actions(Actions.translateBy(0, table.getPrefHeight(), 1f, Interp.fade), Actions.remove())));
        });
    }

    public void showPauseDisabled(){
        pauseDisableDur = 60f;
    }

    /** Show unlock notification for a new recipe. */
    public void showUnlock(UnlockableContent content){
        //some content may not have icons... yet
        //also don't play in the tutorial to prevent confusion
        if(state.isMenu()) return;

        Sounds.uiNotify.play();

        //if there's currently no unlock notification...
        if(lastUnlockTable == null){
            scheduleToast(() -> {
                Table table = new Table(Tex.button);
                table.update(() -> {
                    if(state.isMenu()){
                        table.remove();
                        lastUnlockLayout = null;
                        lastUnlockTable = null;
                    }
                });
                table.margin(12);

                Table in = new Table();

                //create texture stack for displaying
                Image image = new Image(content.uiIcon);
                image.setScaling(Scaling.fit);

                in.add(image).size(8 * 6).pad(2);

                //add to table
                table.add(in).padRight(8);
                table.add("@unlocked");
                table.pack();

                //create container table which will align and move
                Table container = Core.scene.table();
                container.name = "__toast__";
                container.top().add(table);
                container.setTranslation(0, table.getPrefHeight());
                container.actions(Actions.translateBy(0, -table.getPrefHeight(), 1f, Interp.fade), Actions.delay(2.5f),
                //nesting actions() calls is necessary so the right prefHeight() is used
                Actions.run(() -> container.actions(Actions.translateBy(0, table.getPrefHeight(), 1f, Interp.fade), Actions.run(() -> {
                    lastUnlockTable = null;
                    lastUnlockLayout = null;
                }), Actions.remove())));

                lastUnlockTable = container;
                lastUnlockLayout = in;
            });
        }else{
            //max column size
            int col = 3;
            //max amount of elements minus extra 'plus'
            int cap = col * col - 1;

            //get old elements
            Seq<Element> elements = new Seq<>(lastUnlockLayout.getChildren());
            int esize = elements.size;

            //...if it's already reached the cap, ignore everything
            if(esize > cap) return;

            //get size of each element
            float size = 48f / Math.min(elements.size + 1, col);

            lastUnlockLayout.clearChildren();
            lastUnlockLayout.defaults().size(size).pad(2);

            for(int i = 0; i < esize; i++){
                lastUnlockLayout.add(elements.get(i));

                if(i % col == col - 1){
                    lastUnlockLayout.row();
                }
            }

            //if there's space, add it
            if(esize < cap){

                Image image = new Image(content.uiIcon);
                image.setScaling(Scaling.fit);

                lastUnlockLayout.add(image);
            }else{ //else, add a specific icon to denote no more space
                lastUnlockLayout.image(Icon.add);
            }

            lastUnlockLayout.pack();
        }
    }

    private void toggleMenus(){
        shown = !shown;
    }

    private int cachedWaveNum = -1, cachedSpawnSize = -1, cachedGroundSpawns = -1, cachedFlyerSpawns = -1;
    private float cachedSpawnMult = -1f;
    private Object cachedSpawnsRef;
    private ForkQoL.WaveSummary cachedNextWave = new ForkQoL.WaveSummary();
    private boolean waveUnitsHudMode = true;
    private ForkQoL.WaveBoardSummary cachedWaveBoard = new ForkQoL.WaveBoardSummary();
    private float lastWaveBoardTick = -100f;
    private int lastWaveBoardWave = -1, lastWaveBoardEnemies = -1;

    private ForkQoL.WaveSummary nextWaveSummary(){
        if(!state.rules.waves || state.rules.spawns.isEmpty() || (state.rules.winWave > 0 && state.wave >= state.rules.winWave)){
            cachedWaveNum = -1;
            cachedNextWave = new ForkQoL.WaveSummary();
            return cachedNextWave;
        }
        int w = Math.max(0, state.wave - 1);
        int sSize = state.rules.spawns.size;
        int ground = Math.max(1, spawner.countGroundSpawns());
        int flyer = Math.max(1, spawner.countFlyerSpawns());
        float mult = state.isCampaign() ? state.getPlanet().campaignRules.difficulty.enemySpawnMultiplier : 1f;
        if(w == cachedWaveNum && sSize == cachedSpawnSize && cachedSpawnsRef == state.rules.spawns
        && ground == cachedGroundSpawns && flyer == cachedFlyerSpawns && mult == cachedSpawnMult){
            return cachedNextWave;
        }
        cachedWaveNum = w;
        cachedSpawnSize = sSize;
        cachedSpawnsRef = state.rules.spawns;
        cachedGroundSpawns = ground;
        cachedFlyerSpawns = flyer;
        cachedSpawnMult = mult;
        cachedNextWave = ForkQoL.summarizeWave(state.rules.spawns, w, ground, flyer, mult);
        return cachedNextWave;
    }

    private ForkQoL.WaveBoardSummary currentWaveBoard(){
        if(!state.rules.waves){
            if(!cachedWaveBoard.entries.isEmpty()){
                cachedWaveBoard = new ForkQoL.WaveBoardSummary();
            }
            return cachedWaveBoard;
        }
        ForkQoL.WaveSummary next = nextWaveSummary();
        if(state.wave != lastWaveBoardWave || state.enemies != lastWaveBoardEnemies || Math.abs(Time.time - lastWaveBoardTick) >= 6f){
            lastWaveBoardWave = state.wave;
            lastWaveBoardEnemies = state.enemies;
            lastWaveBoardTick = Time.time;
            Seq<Unit> active = state.rules.waveTeam != null ? state.rules.waveTeam.data().units : null;
            cachedWaveBoard = ForkQoL.buildWaveBoard(active, next);
        }
        return cachedWaveBoard;
    }

    private static final Color waveIconOutlineColor = Color.valueOf("ff3f3f");

    private Element createSingleUnitIcon(ForkQoL.WaveUnitEntry entry, float iconSize){
        return new Element(){
            @Override
            public void draw(){
                TextureRegion reg = entry.type.uiIcon;
                if(reg != null && reg.found()){
                    float sz = Scl.scl(iconSize);
                    float ow = Scl.scl(1f);
                    float od = ow * 0.7071f;
                    float aspect = (float)reg.width / Math.max(1, reg.height);
                    float dw = aspect >= 1f ? sz : sz * aspect;
                    float dh = aspect >= 1f ? sz / aspect : sz;
                    float cx = x + width / 2f;
                    float cy = y + height / 2f;

                    Draw.color(1f, 1f, 1f, parentAlpha);
                    Draw.mixcol(waveIconOutlineColor, 1f);
                    Draw.rect(reg, cx - ow, cy, dw, dh);
                    Draw.rect(reg, cx + ow, cy, dw, dh);
                    Draw.rect(reg, cx, cy - ow, dw, dh);
                    Draw.rect(reg, cx, cy + ow, dw, dh);
                    Draw.rect(reg, cx - od, cy - od, dw, dh);
                    Draw.rect(reg, cx + od, cy - od, dw, dh);
                    Draw.rect(reg, cx - od, cy + od, dw, dh);
                    Draw.rect(reg, cx + od, cy + od, dw, dh);
                    Draw.mixcol();

                    Draw.color(1f, 1f, 1f, parentAlpha);
                    Draw.rect(reg, cx, cy, dw, dh);
                }
                if(entry.isBoss()){
                    Draw.color(Pal.health, parentAlpha);
                    Fill.circle(x + width - Scl.scl(2f), y + height - Scl.scl(2f), Scl.scl(2.3f));
                }
                Draw.mixcol();
                Draw.reset();
            }
        };
    }

    private String formatUnitHoverHp(ForkQoL.WaveUnitEntry entry){
        boolean hasActive = entry.activeCount > 0 && entry.activeHp > 0.5f;
        boolean hasNext = entry.nextCount > 0 && entry.nextHp > 0.5f;
        if(hasActive && hasNext){
            return "[lightgray]([white]" + ForkQoL.formatCompactHp(entry.activeHp) + "[] +" + ForkQoL.formatCompactHp(entry.nextHp) + ")[]";
        }
        if(hasActive){
            return "[lightgray]([white]" + ForkQoL.formatCompactHp(entry.activeHp) + "[])[]";
        }
        if(hasNext){
            return "[lightgray](+" + ForkQoL.formatCompactHp(entry.nextHp) + ")[]";
        }
        return "";
    }

    private void populateWaveHoverOverlay(Table card, String header, boolean hasBoss, Seq<ForkQoL.WaveUnitEntry> units, boolean showTierTags){
        card.clearChildren();
        if(units == null || units.isEmpty()) return;

        card.margin(3f, 6f, 3f, 6f).top().left();
        float baseScale = waveUnitFontScale();
        float hdrScale = baseScale;
        boolean twoCols = units.size > 3;
        float rowScale = (twoCols ? (showTierTags ? 0.88f : 0.92f) : 1f) * baseScale;

        Label hdr = card.label(() -> "[accent]" + header + "[]" + (hasBoss ? " [scarlet]" + Core.bundle.get("hud.wave.boss", "BOSS") + "[]" : "")).style(Styles.smallLabel).left().get();
        hdr.setFontScale(hdrScale);
        card.row();
        card.image().color(Pal.gray).height(1f).growX().padTop(1f).padBottom(2f).row();

        int limit = twoCols ? (units.size > 6 ? 5 : units.size) : units.size;
        float iconSz = twoCols ? 14f : 17f;

        card.table(grid -> {
            grid.left().top();
            for(int i = 0; i < limit; i++){
                ForkQoL.WaveUnitEntry entry = units.get(i);
                grid.table(cell -> {
                    cell.left();
                    if(showTierTags){
                        Label tLbl = cell.add("[accent]T" + ForkQoL.unitTier(entry.type) + "[]", Styles.smallLabel).padRight(2f).get();
                        tLbl.setFontScale(rowScale);
                    }
                    cell.add(createSingleUnitIcon(entry, iconSz)).size(iconSz, iconSz).padRight(twoCols ? 3f : 4f);
                    String text = ForkQoL.formatWaveUnitCounts(entry.activeCount, entry.nextCount);
                    if(!twoCols){
                        String hp = formatUnitHoverHp(entry);
                        if(!hp.isEmpty()) text += " " + hp;
                    }
                    Label lbl = cell.add(text, Styles.smallLabel).left().get();
                    lbl.setFontScale(rowScale);
                }).left().padRight(twoCols && i % 2 == 0 ? 6f : 0f).padBottom(1f);

                if(!twoCols || i % 2 == 1){
                    grid.row();
                }
            }
            if(twoCols && units.size > 6){
                Label moreLbl = grid.add("[lightgray]+" + (units.size - 5) + "[]", Styles.smallLabel).left().padLeft(2f).get();
                moreLbl.setFontScale(rowScale);
            }
        }).left();
    }

    private Element createTierGroupIcon(ForkQoL.WaveTierGroup group, float iconSize){
        int showCount = Math.min(group.units.size, 3);
        return new Element(){
            @Override
            public void draw(){
                float sz = Scl.scl(iconSize);
                float step = Scl.scl(6f);
                float ow = Scl.scl(1f);
                float od = ow * 0.7071f;
                for(int i = showCount - 1; i >= 0; i--){
                    TextureRegion reg = group.units.get(i).type.uiIcon;
                    if(reg == null || !reg.found()) continue;
                    float aspect = (float)reg.width / Math.max(1, reg.height);
                    float dw = aspect >= 1f ? sz : sz * aspect;
                    float dh = aspect >= 1f ? sz / aspect : sz;
                    float cx = x + i * step + sz / 2f;
                    float cy = y + height / 2f;

                    Draw.color(1f, 1f, 1f, parentAlpha);
                    Draw.mixcol(waveIconOutlineColor, 1f);
                    Draw.rect(reg, cx - ow, cy, dw, dh);
                    Draw.rect(reg, cx + ow, cy, dw, dh);
                    Draw.rect(reg, cx, cy - ow, dw, dh);
                    Draw.rect(reg, cx, cy + ow, dw, dh);
                    Draw.rect(reg, cx - od, cy - od, dw, dh);
                    Draw.rect(reg, cx + od, cy - od, dw, dh);
                    Draw.rect(reg, cx - od, cy + od, dw, dh);
                    Draw.rect(reg, cx + od, cy + od, dw, dh);
                    Draw.mixcol();

                    float bright = i > 0 ? Math.max(0.45f, 1f - i * 0.25f) : 1f;
                    Draw.color(bright, bright, bright, parentAlpha);
                    Draw.rect(reg, cx, cy, dw, dh);
                }
                if(group.hasBoss){
                    Draw.color(Pal.health, parentAlpha);
                    Fill.circle(x + width - Scl.scl(2f), y + height - Scl.scl(2f), Scl.scl(2.5f));
                }
                Draw.mixcol();
                Draw.reset();
            }
        };
    }

    private float waveInfoRowHeight(){
        return Fonts.def != null ? Fonts.def.getLineHeight() / Scl.scl(1f) : 26f;
    }

    private float waveUnitFontScale(){
        return mobile ? 0.72f : 1f;
    }

    private float waveUnitCountWidth(float fontScale){
        float fallback = 88f * fontScale;
        if(Fonts.def == null) return fallback;
        GlyphLayout lay = Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        try{
            lay.setText(Fonts.def, "999+999");
            float measured = (lay.width / Math.max(0.01f, Scl.scl(1f))) * fontScale;
            return Math.max(24f, (float)Math.ceil(measured) + 4f);
        }finally{
            Pools.free(lay);
        }
    }

    private final FloatSeq waveUiVerts = new FloatSeq();

    private void buildRoundedRectVerts(float x, float y, float w, float h, float r){
        waveUiVerts.clear();
        float cr = Math.min(r, Math.min(w, h) * 0.5f);
        int segs = 4;
        // Bottom-right: -90 -> 0
        for(int i = 0; i <= segs; i++){
            float ang = -90f + 90f * i / segs;
            waveUiVerts.add(x + w - cr + Mathf.cosDeg(ang) * cr, y + cr + Mathf.sinDeg(ang) * cr);
        }
        // Top-right: 0 -> 90
        for(int i = 0; i <= segs; i++){
            float ang = 90f * i / segs;
            waveUiVerts.add(x + w - cr + Mathf.cosDeg(ang) * cr, y + h - cr + Mathf.sinDeg(ang) * cr);
        }
        // Top-left: 90 -> 180
        for(int i = 0; i <= segs; i++){
            float ang = 90f + 90f * i / segs;
            waveUiVerts.add(x + cr + Mathf.cosDeg(ang) * cr, y + h - cr + Mathf.sinDeg(ang) * cr);
        }
        // Bottom-left: 180 -> 270
        for(int i = 0; i <= segs; i++){
            float ang = 180f + 90f * i / segs;
            waveUiVerts.add(x + cr + Mathf.cosDeg(ang) * cr, y + cr + Mathf.sinDeg(ang) * cr);
        }
    }

    private void fillRoundedRect(float x, float y, float w, float h, float r){
        buildRoundedRectVerts(x, y, w, h, r);
        int count = waveUiVerts.size / 2;
        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        float[] items = waveUiVerts.items;
        for(int i = 0; i < count; i += 2){
            int i0 = i % count;
            int i1 = (i + 1) % count;
            int i2 = (i + 2) % count;
            Fill.quad(
                cx, cy,
                items[i0 * 2], items[i0 * 2 + 1],
                items[i1 * 2], items[i1 * 2 + 1],
                items[i2 * 2], items[i2 * 2 + 1]
            );
        }
    }

    private void strokeRoundedRect(float x, float y, float w, float h, float r, float stroke){
        Lines.stroke(stroke);
        buildRoundedRectVerts(x + stroke * 0.5f, y + stroke * 0.5f, w - stroke, h - stroke, Math.max(0f, r - stroke * 0.5f));
        Lines.polyline(waveUiVerts, true);
    }

    private float waveUnitChipWidth(){
        return 34f + 4f + waveUnitCountWidth(waveUnitFontScale());
    }

    private float waveLeftSectionWidth(){
        return waveUnitChipWidth() * 2f + 8f;
    }

    private float waveSwapButtonHeight(){
        return Math.max(28f, waveInfoRowHeight() + 6f);
    }

    private float waveSwapButtonWidth(){
        return Math.round(waveSwapButtonHeight() * 1.2f);
    }

    private float waveLeftSectionMinHeight(){
        // 3 top rows + top wrap pad (4) + divider clearance (2) + swap button height + bottom pad (1)
        return waveInfoRowHeight() * 3f + waveSwapButtonHeight() + 7f;
    }

    private void addEmptyTierSlot(Table row, float chipW, float rowH, int tier){
        Table slot = new Table();
        slot.center();
        Label lbl = slot.label(() -> tier > 0 ? "T" + tier : "\u2014").center().get();
        lbl.setFontScale(waveUnitFontScale() * 0.9f);
        lbl.setColor(1f, 1f, 1f, 0.22f);
        row.add(slot).minWidth(chipW).growX().uniformX().height(rowH).pad(0f, 2f, 0f, 2f);
    }

    private Table createWaveSwapButton(Boolp visible, Runnable onClick){
        boolean[] pressed = {false};
        float[] hoverAnim = {0f};
        float[] pressAnim = {0f};
        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float r = Scl.scl(4f);
                Draw.color(0f, 0f, 0f, Mathf.lerp(0.35f, 0.22f, hoverAnim[0]) * parentAlpha);
                fillRoundedRect(x, y, width, height, r);
                float sheen = 0.16f * hoverAnim[0] + 0.16f * pressAnim[0];
                if(sheen > 0.005f){
                    Draw.color(1f, 1f, 1f, sheen * parentAlpha);
                    fillRoundedRect(x, y, width, height, r);
                }
                float borderAlpha = Mathf.clamp(Mathf.lerp(0.18f, 0.72f, hoverAnim[0]) + 0.20f * pressAnim[0], 0f, 0.92f);
                Draw.color(1f, 1f, 1f, borderAlpha * parentAlpha);
                strokeRoundedRect(x, y, width, height, r, Scl.scl(1f));
                Draw.reset();
            }
        };
        btn.touchable = Touchable.enabled;
        btn.add(new Element(){
            @Override
            public void draw(){
                if(width <= 0f || height <= 0f) return;
                float size = Math.min(width, height) * 0.58f;
                float s = size / 16f;
                float ox = x + (width - size) * 0.5f;
                float oy = y + (height - size) * 0.5f;
                float stroke = 1.6f * s;
                float capR = stroke * 0.5f;
                float bright = Mathf.lerp(0.84f, 1.0f, Math.max(hoverAnim[0], pressAnim[0]));
                Draw.color(bright, bright, bright, parentAlpha);
                Lines.stroke(stroke);

                // Top harpoon: (2,5) -> (13,5) -> (10,2) in 16x16 Y-down SVG space
                float t0x = ox + 2f * s, t0y = oy + (16f - 5f) * s;
                float t1x = ox + 13f * s, t1y = oy + (16f - 5f) * s;
                float t2x = ox + 10f * s, t2y = oy + (16f - 2f) * s;
                Lines.line(t0x, t0y, t1x, t1y, false);
                Lines.line(t1x, t1y, t2x, t2y, false);
                Fill.circle(t0x, t0y, capR);
                Fill.circle(t1x, t1y, capR);
                Fill.circle(t2x, t2y, capR);

                // Bottom harpoon: (14,11) -> (3,11) -> (6,14) in 16x16 Y-down SVG space
                float b0x = ox + 14f * s, b0y = oy + (16f - 11f) * s;
                float b1x = ox + 3f * s, b1y = oy + (16f - 11f) * s;
                float b2x = ox + 6f * s, b2y = oy + (16f - 14f) * s;
                Lines.line(b0x, b0y, b1x, b1y, false);
                Lines.line(b1x, b1y, b2x, b2y, false);
                Fill.circle(b0x, b0y, capR);
                Fill.circle(b1x, b1y, capR);
                Fill.circle(b2x, b2y, capR);

                Draw.reset();
            }
        }).grow();
        btn.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0 && visible.get()){
                    pressed[0] = true;
                }
                return false;
            }
        });
        btn.update(() -> {
            boolean over = false;
            if(visible.get() && !Core.scene.hasDialog()){
                float mx = Core.input.mouseX(), my = Core.input.mouseY();
                if(mx >= 0f && my >= 0f && mx <= Core.graphics.getWidth() && my <= Core.graphics.getHeight()){
                    Vec2 local = btn.stageToLocalCoordinates(Tmp.v2.set(mx, my));
                    over = local.x >= 0f && local.y >= 0f && local.x <= btn.getWidth() && local.y <= btn.getHeight();
                }
            }
            if(!over || !Core.input.isTouched()){
                pressed[0] = false;
            }
            hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], over ? 1f : 0f, 0.28f);
            pressAnim[0] = Mathf.lerpDelta(pressAnim[0], pressed[0] ? 1f : 0f, 0.45f);
        });
        btn.clicked(() -> {
            if(visible.get()){
                onClick.run();
            }
        });
        btn.visible(visible);
        return btn;
    }

    private void addTierGroupChip(Table row, String slotKey, ForkQoL.WaveTierGroup group, float rowH, Cons<String> onEnter, Cons<String> onExit){
        float chipW = waveUnitChipWidth();
        int showCount = Math.min(group.units.size, 3);
        float iconW = 22f + Math.max(0, showCount - 1) * 6f;
        Table chip = new Table();
        chip.left();
        chip.touchable = Touchable.enabled;
        chip.add(createTierGroupIcon(group, 22f)).size(iconW, 22f).padRight(4f);
        Label cntLbl = chip.label(() -> ForkQoL.formatWaveUnitCounts(group.activeCount, group.nextCount))
            .minWidth(chipW - iconW - 4f)
            .growX()
            .left()
            .get();
        cntLbl.setFontScale(waveUnitFontScale());
        cntLbl.setAlignment(Align.left);
        chip.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) onEnter.get(slotKey);
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1) onExit.get(slotKey);
            }
        });
        row.add(chip).minWidth(chipW).growX().uniformX().height(rowH).left().pad(0f, 2f, 0f, 2f);
    }

    private static String normalizeDigitsForWidth(CharSequence text){
        StringBuilder out = new StringBuilder(text.length());
        boolean inBracket = false;
        for(int i = 0; i < text.length(); i++){
            char c = text.charAt(i);
            if(c == '['){
                inBracket = true;
                out.append(c);
            }else if(c == ']' && inBracket){
                inBracket = false;
                out.append(c);
            }else if(!inBracket && c >= '0' && c <= '9'){
                out.append('0');
            }else{
                out.append(c);
            }
        }
        return out.toString();
    }

    private static final java.util.regex.Pattern TRAILING_TIMER_PATTERN =
        java.util.regex.Pattern.compile("(?<!\\n)[ \\t]+((?:\\[[#a-zA-Z0-9_-]*\\])*\\d+(?::\\d{2})?(?:\\[\\])?)$");

    public static String ensureTimerOnOwnRow(String text){
        if(text == null || text.isEmpty()) return text;
        return TRAILING_TIMER_PATTERN.matcher(text).replaceFirst("\n$1");
    }

    public static float stepBufferedWidth(float currentWidth, float targetWidth, float pad, float minWidth, float holdSeconds, float deltaSeconds, float[] state){
        float desired = Math.max(minWidth, targetWidth + pad);
        if(currentWidth <= 0f){
            state[0] = -1f;
            state[1] = 0f;
            return desired;
        }
        if(desired > currentWidth){
            state[0] = -1f;
            state[1] = 0f;
            return desired;
        }
        if(desired < currentWidth - pad){
            if(state[0] > 0f && Math.abs(desired - state[0]) <= pad){
                state[1] += deltaSeconds;
            }else{
                state[0] = desired;
                state[1] = 0f;
            }
            if(state[1] >= holdSeconds){
                state[0] = -1f;
                state[1] = 0f;
                return desired;
            }
        }else{
            state[0] = -1f;
            state[1] = 0f;
        }
        return currentWidth;
    }

    private final StringBuilder lastBriefWaveText = new StringBuilder();
    private float lastMeasuredBriefWaveWidth = 0f;

    private static boolean sameChars(CharSequence a, CharSequence b){
        int len = a.length();
        if(len != b.length()) return false;
        for(int i = 0; i < len; i++){
            if(a.charAt(i) != b.charAt(i)) return false;
        }
        return true;
    }

    private float measureBriefWaveWidth(CharSequence text){
        if(text == null || text.length() == 0 || Fonts.def == null) return 0f;
        GlyphLayout layout = Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        try{
            boolean markup = Fonts.def.getData().markupEnabled;
            Fonts.def.getData().markupEnabled = true;
            float maxW = (mobile ? 145f : 185f) * Scl.scl(1f);
            layout.setText(Fonts.def, normalizeDigitsForWidth(text), Color.white, maxW, Align.left, true);
            Fonts.def.getData().markupEnabled = markup;
            float raw = layout.width / Scl.scl(1f);
            if(raw <= 0.5f) return 0f;
            float quantized = (float)Math.ceil((raw + 4f) / 4f) * 4f;
            return Mathf.clamp(quantized, 32f, mobile ? 145f : 185f);
        }finally{
            Pools.free(layout);
        }
    }

    private Table makeStatusTable(){
        Table table = new Table(Tex.wavepane);
        table.left();

        IntFormat
        enemycf = new IntFormat("wave.enemycore"),
        enemycsf = new IntFormat("wave.enemycores");

        StringBuilder builder = new StringBuilder();

        table.name = "waves";

        table.margin(4f, 6f, 10f, 6f).left();

        Bits statuses = new Bits();
        Boolp playerHasPayloads = () -> !player.dead() && player.unit() instanceof Payloadc pay && !pay.payloads().isEmpty();

        Table playerView = new Table();
        playerView.center().left();

        Table statusRow = new Table();
        statusRow.left();
        boolean[] hasVisibleStatuses = {false};

        playerView.update(() -> {
            Bits applied = player.dead() ? null : player.unit().statusBits();
            if(applied == null){
                if(!statuses.isEmpty()){
                    statusRow.clearChildren();
                    statuses.clear();
                }
                hasVisibleStatuses[0] = false;
            }else if(!statuses.equals(applied)){
                statusRow.clearChildren();
                int shown = 0;
                int perRow = Math.max(4, (int)((waveLeftSectionWidth() - (waveSwapButtonWidth() + 8f)) / 20f));
                for(StatusEffect effect : content.statusEffects()){
                    if(applied.get(effect.id) && effect.uiIcon.found()){
                        if(shown > 0 && shown % perRow == 0) statusRow.row();
                        statusRow.image(effect.uiIcon).scaling(Scaling.fit).size(18f).pad(1f).get()
                        .addListener(new Tooltip(l -> l.label(() ->
                            player.dead() ? "" : effect.localizedName + " [lightgray]" + ConsumeBars.formatUnitStatusDuration(effect, player.unit().getDuration(effect))).style(Styles.outlineLabel)));
                        shown++;
                    }
                }
                statuses.set(applied);
                hasVisibleStatuses[0] = shown > 0;
            }
        });

        playerView.table(topRow -> {
            topRow.left();
            topRow.stack(
                new Element(){
                    @Override
                    public void draw(){
                        float b = Scl.scl(10f);
                        float t = Scl.scl(2f);
                        Draw.color(player != null && player.team() != null ? player.team().color : Pal.accent, parentAlpha);
                        // Top-left
                        Fill.crect(x, y + height - t, b, t);
                        Fill.crect(x, y + height - b, t, b);
                        // Top-right
                        Fill.crect(x + width - b, y + height - t, b, t);
                        Fill.crect(x + width - t, y + height - b, t, b);
                        // Bottom-left
                        Fill.crect(x, y, b, t);
                        Fill.crect(x, y, t, b);
                        // Bottom-right
                        Fill.crect(x + width - b, y, b, t);
                        Fill.crect(x + width - t, y, t, b);
                        Draw.reset();
                    }
                },
                new Table(img -> {
                    img.image(() -> player.icon()).scaling(Scaling.bounded).grow().pad(4f);
                    img.addListener(new ClickListener(){
                        @Override
                        public void clicked(InputEvent event, float x, float y){
                            if(!player.dead() && mobile){
                                event.stop();
                                Call.unitClear(player);
                                control.input.recentRespawnTimer = 1f;
                                control.input.controlledType = null;
                                control.input.droppingItem = false;
                            }
                        }
                    });
                })
            ).size(54f).padRight(6f);

            topRow.table(barsCol -> {
                barsCol.center().left();

                // Health bar (matching info-menu Bar visual, thinner + current value only)
                barsCol.add(new Bar(
                    new Prov<>(){
                        long lastCur = Long.MIN_VALUE;
                        String cached = "";

                        @Override
                        public CharSequence get(){
                            if(player.dead()){
                                return "0";
                            }
                            float cur = player.unit().health;
                            long curKey = Float.isNaN(cur) || cur <= 0f ? 0L : (long)Math.ceil(cur);
                            if(curKey != lastCur || cached.isEmpty()){
                                lastCur = curKey;
                                cached = ConsumeBars.formatHealthValue(cur);
                            }
                            return cached;
                        }
                    },
                    () -> Pal.health,
                    () -> player.dead() ? 0f : player.unit().healthf()
                ).fontScale(0.78f).blink(Color.white)).height(14f).growX().row();

                // Shield bar (matching info-menu Bar visual, thinner + current value only, 0px height when hidden)
                barsCol.collapser(t -> {
                    t.add(new Bar(
                        () -> {
                            if(player.dead()) return "";
                            float val = player.unit().shield;
                            var ab = Structs.find(player.unit().abilities, a -> a instanceof ShieldArcAbility);
                            if(ab instanceof ShieldArcAbility sa){
                                val = sa.data;
                            }
                            return ConsumeBars.formatHealthValue(val);
                        },
                        () -> Pal.accent,
                        () -> {
                            if(player.dead()) return 0f;
                            float val = player.unit().shield;
                            var ab = Structs.find(player.unit().abilities, a -> a instanceof ForceFieldAbility || a instanceof ShieldArcAbility);
                            if(ab instanceof ForceFieldAbility ff && ff.max > 0f){
                                return Mathf.clamp(val / ff.max);
                            }else if(ab instanceof ShieldArcAbility sa && sa.max > 0f){
                                return Mathf.clamp(sa.data / sa.scaledMax(player.unit()));
                            }
                            return val > 0.1f ? 1f : 0f;
                        }
                    ).fontScale(0.78f).blink(Color.white)).height(14f).growX().padTop(3f);
                }, () -> {
                    if(player.dead()) return false;
                    if(player.unit().shield > 0.1f) return true;
                    var ab = Structs.find(player.unit().abilities, a -> a instanceof ShieldArcAbility);
                    return ab instanceof ShieldArcAbility sa && sa.data > 0.1f;
                }).growX().row();

                // Ammo / Payload / Item bar (matching info-menu Bar visual, thinner + current value only, 0px height when hidden)
                barsCol.collapser(t -> {
                    final Item[] lastItem = {null};
                    final Color cachedItemColor = new Color(Pal.items);
                    t.add(new Bar(
                        () -> {
                            if(player.dead()) return "";
                            if(player.displayAmmo()){
                                return Math.round(player.unit().ammof() * 100f) + "%";
                            }
                            if(player.unit() instanceof Payloadc pay && !pay.payloads().isEmpty()){
                                return ConsumeBars.formatCompact(Math.round(pay.payloadUsed()));
                            }
                            if(player.unit().hasItem()){
                                return ConsumeBars.formatCompact(player.unit().stack.amount);
                            }
                            return "";
                        },
                        () -> {
                            if(player.dead()) return Pal.ammo;
                            if(player.displayAmmo()) return Pal.ammo;
                            if(playerHasPayloads.get()) return Pal.items;
                            if(player.unit().hasItem()){
                                Item item = player.unit().stack.item;
                                if(item != lastItem[0]){
                                    lastItem[0] = item;
                                    cachedItemColor.set(ConsumeBars.barColor(item != null ? item.color : null));
                                }
                                return cachedItemColor;
                            }
                            return Pal.items;
                        },
                        () -> {
                            if(player.dead()) return 0f;
                            if(player.displayAmmo()) return player.unit().ammof();
                            if(player.unit() instanceof Payloadc pay && !pay.payloads().isEmpty()){
                                return player.unit().type().payloadCapacity > 0f ? pay.payloadUsed() / player.unit().type().payloadCapacity : 0f;
                            }
                            if(player.unit().hasItem()){
                                return ConsumeBars.fraction(player.unit().stack.amount, player.unit().itemCapacity());
                            }
                            return 0f;
                        }
                    ).icon(() -> !player.dead() && !player.displayAmmo() && !playerHasPayloads.get() && player.unit().hasItem() && player.unit().stack.item != null
                        ? player.unit().stack.item.uiIcon : null
                    ).fontScale(0.78f).blink(Color.white)).height(14f).growX().padTop(3f);
                }, () -> !player.dead() && (player.displayAmmo() || playerHasPayloads.get() || player.unit().hasItem())).growX().row();
            }).center().growX();
        }).growX().row();

        // Collapsible status icon row below the icon + bars
        playerView.collapser(stWrap -> stWrap.left().add(statusRow).left().padTop(4f), () -> hasVisibleStatuses[0]).growX().left().row();

        Table waveUnitsView = new Table();
        waveUnitsView.top().left();
        Table waveGrid = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                if(width <= 0f || height <= 0f) return;
                float rH = height / 4f;
                float t = Scl.scl(1f);
                float inset = Scl.scl(2f);
                Draw.color(1f, 1f, 1f, 0.08f * parentAlpha);
                // Horizontal hairlines between Row 1/2, Row 2/3, and Row 3/4
                Fill.crect(x + inset, y + rH * 3f - t * 0.5f, width - inset * 2f, t);
                Fill.crect(x + inset, y + rH * 2f - t * 0.5f, width - inset * 2f, t);
                Fill.crect(x + inset, y + rH - t * 0.5f, width - inset * 2f, t);
                // Vertical hairline between Col 1 and Col 2 across Rows 1-3 only
                Fill.crect(x + width * 0.5f - t * 0.5f, y + rH, t, height - rH - inset);
                Draw.reset();
            }
        };
        waveGrid.top().left();

        String[] hoveredSlotKey = {null};
        String[] renderedHoverKey = {null};
        ForkQoL.WaveDomainRows[] latestRows = {null};

        Table hoverCard = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float padOut = Scl.scl(2f);
                Draw.color(0f, 0f, 0f, 0.45f * parentAlpha);
                Fill.crect(x - padOut, y - padOut, width + padOut * 2f, height + padOut * 2f);
                Draw.color(0.08f, 0.07f, 0.07f, 0.94f * parentAlpha);
                Fill.crect(x, y, width, height);
                Draw.color(Pal.accent, 0.55f * parentAlpha);
                Lines.stroke(Scl.scl(1.5f));
                Lines.rect(x, y, width, height);
                Draw.reset();
            }
        };
        hoverCard.touchable = Touchable.disabled;

        Table hoverOverlayWrap = new Table(){
            @Override public float getPrefWidth(){ return 0f; }
            @Override public float getPrefHeight(){ return 0f; }
            @Override public float getMinWidth(){ return 0f; }
            @Override public float getMinHeight(){ return 0f; }
        };
        hoverOverlayWrap.touchable = Touchable.disabled;
        hoverOverlayWrap.center();
        hoverOverlayWrap.add(hoverCard).pad(6f, 10f, 6f, 10f);
        hoverOverlayWrap.visible(() -> hoveredSlotKey[0] != null && !hoverCard.getChildren().isEmpty());

        waveUnitsView.stack(new Table(wrap -> {
            wrap.top().left();
            wrap.add(waveGrid).growX().top().left().padTop(4f).padBottom(4f);
        }), hoverOverlayWrap).grow().top().left();

        Cons<String> onHoverEnter = key -> hoveredSlotKey[0] = key;
        Cons<String> onHoverExit = key -> {
            if(key.equals(hoveredSlotKey[0])) hoveredSlotKey[0] = null;
        };

        StringBuilder waveSigBuilder = new StringBuilder();
        StringBuilder lastWaveSigBuf = new StringBuilder();
        waveUnitsView.update(() -> {
            ForkQoL.WaveBoardSummary board = currentWaveBoard();
            waveSigBuilder.setLength(0);
            for(int i = 0; i < board.entries.size; i++){
                ForkQoL.WaveUnitEntry e = board.entries.get(i);
                waveSigBuilder.append(e.type.id).append(':').append(e.activeCount).append(':').append(e.nextCount).append(':').append(e.isBoss() ? 1 : 0).append(';');
            }
            if(!sameChars(waveSigBuilder, lastWaveSigBuf)){
                lastWaveSigBuf.setLength(0);
                lastWaveSigBuf.append(waveSigBuilder);

                waveGrid.clearChildren();
                float rowH = waveInfoRowHeight();
                float chipW = waveUnitChipWidth();
                ForkQoL.WaveDomainRows rows = ForkQoL.groupWaveBoardByDomain(board);
                latestRows[0] = rows;
                renderedHoverKey[0] = "__dirty__";

                int col1Tier = rows.maxTier;
                int col2Tier = rows.maxTier >= 2 ? rows.maxTier - 1 : 0;

                for(int r = 0; r < rows.topRows.size; r++){
                    ForkQoL.WaveDomainRow dRow = rows.topRows.get(r);
                    waveGrid.table(row -> {
                        row.left();
                        if(dRow.col1 != null){
                            addTierGroupChip(row, dRow.name + ":1", dRow.col1, rowH, onHoverEnter, onHoverExit);
                        }else{
                            addEmptyTierSlot(row, chipW, rowH, col1Tier);
                        }
                        if(dRow.col2 != null){
                            addTierGroupChip(row, dRow.name + ":2", dRow.col2, rowH, onHoverEnter, onHoverExit);
                        }else{
                            addEmptyTierSlot(row, chipW, rowH, col2Tier);
                        }
                    }).height(rowH).left().growX().row();
                }

                for(int padRow = rows.topRows.size; padRow < 3; padRow++){
                    waveGrid.table(row -> {
                        row.left();
                        addEmptyTierSlot(row, chipW, rowH, col1Tier);
                        addEmptyTierSlot(row, chipW, rowH, col2Tier);
                    }).height(rowH).left().growX().row();
                }

                if(!rows.lowTiers.isEmpty()){
                    waveGrid.table(row -> {
                        row.left();
                        row.touchable = Touchable.enabled;
                        Label lowLbl = row.label(() -> ForkQoL.formatLowTierRow(rows.lowTiers))
                            .padLeft(2f)
                            .padRight(waveSwapButtonWidth() + 6f)
                            .left()
                            .get();
                        lowLbl.setFontScale(waveUnitFontScale());
                        row.addListener(new InputListener(){
                            @Override
                            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                                if(pointer == -1) onHoverEnter.get("low");
                            }

                            @Override
                            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                                if(pointer == -1) onHoverExit.get("low");
                            }
                        });
                    }).height(rowH).left().growX().row();
                }else{
                    waveGrid.add().height(rowH).growX().row();
                }
            }

            String curHover = hoveredSlotKey[0];
            if(!java.util.Objects.equals(curHover, renderedHoverKey[0])){
                renderedHoverKey[0] = curHover;
                ForkQoL.WaveDomainRows rows = latestRows[0];
                if(curHover == null || rows == null){
                    hoverCard.clearChildren();
                }else if("low".equals(curHover)){
                    if(rows.lowTiers.isEmpty()){
                        hoveredSlotKey[0] = null;
                        hoverCard.clearChildren();
                    }else{
                        populateWaveHoverOverlay(hoverCard, Core.bundle.format("hud.wave.others", rows.lowTiers.tierRangeLabel()), rows.lowTiers.hasBoss, rows.lowTiers.units, true);
                    }
                }else{
                    ForkQoL.WaveTierGroup found = null;
                    String foundHeader = null;
                    for(int i = 0; i < rows.topRows.size; i++){
                        ForkQoL.WaveDomainRow dRow = rows.topRows.get(i);
                        if((dRow.name + ":1").equals(curHover) && dRow.col1 != null){
                            found = dRow.col1;
                            foundHeader = dRow.localizedName() + " T" + dRow.col1.tier;
                            break;
                        }
                        if((dRow.name + ":2").equals(curHover) && dRow.col2 != null){
                            found = dRow.col2;
                            foundHeader = dRow.localizedName() + " T" + dRow.col2.tier;
                            break;
                        }
                    }
                    if(found == null){
                        hoveredSlotKey[0] = null;
                        hoverCard.clearChildren();
                    }else{
                        populateWaveHoverOverlay(hoverCard, foundHeader, found.hasBoss, found.units, false);
                    }
                }
            }
        });

        Boolp canShowWaveUnits = () -> state.rules.waves && !currentWaveBoard().entries.isEmpty();
        Boolp showingWaveUnits = () -> waveUnitsHudMode && canShowWaveUnits.get();

        Table leftContent = new Table();
        leftContent.top().left();

        boolean[] lastShowWave = {showingWaveUnits.get()};
        leftContent.add(lastShowWave[0] ? waveUnitsView : playerView).grow().left();
        leftContent.update(() -> {
            boolean showWave = showingWaveUnits.get();
            if(showWave != lastShowWave[0]){
                lastShowWave[0] = showWave;
                if(!showWave) hoveredSlotKey[0] = null;
                leftContent.clearChildren();
                leftContent.add(showWave ? waveUnitsView : playerView).grow().left();
            }
        });

        Table swapLayer = new Table(){
            @Override public float getPrefWidth(){ return 0f; }
            @Override public float getPrefHeight(){ return 0f; }
            @Override public float getMinWidth(){ return 0f; }
            @Override public float getMinHeight(){ return 0f; }
        };
        swapLayer.bottom().right();
        swapLayer.add(createWaveSwapButton(canShowWaveUnits, () -> {
            waveUnitsHudMode = !waveUnitsHudMode;
        })).size(waveSwapButtonWidth(), waveSwapButtonHeight()).padBottom(1f).padRight(2f);

        Stack leftHost = new Stack(leftContent, swapLayer);

        float leftWidth = waveLeftSectionWidth();
        Cell<Stack> leftHostCell = table.add(leftHost).width(leftWidth).minHeight(waveLeftSectionMinHeight()).growY().fill().padBottom(-5f);

        Image dividerImg = new Image(){
            @Override public float getPrefWidth(){ return visible ? super.getPrefWidth() : 0f; }
            @Override public float getMinWidth(){ return visible ? super.getMinWidth() : 0f; }
        };
        dividerImg.setColor(Pal.gray);
        Cell<Image> dividerCell = table.add(dividerImg).width(2f).growY().padLeft(6f).padRight(6f);

        Cell[] lcell = {null};
        currentStatusRightWidth = -1f;
        pendingSmallerRightWidth = -1f;
        rightWidthShrinkTimer = 0f;
        lastAppliedRightWidth = -1f;
        lastStatusHasRightText = true;
        lastStatusCanSkip = true;
        lastHudExtWidth = 0f;
        lastHudStraightBottom = false;

        lcell[0] = table.labelWrap(() -> {
            builder.setLength(0);

            //mission overrides everything
            if(state.rules.mission != null && state.rules.mission.length() > 0){
                builder.append(state.rules.mission);
            }else if(state.rules.objectives.any()){
                boolean first = true;
                for(var obj : state.rules.objectives){
                    if(!obj.qualified() || obj.hidden) continue;

                    String text = obj.text();
                    if(text != null && !text.isEmpty()){
                        if(obj instanceof MapObjectives.TimerObjective){
                            text = ensureTimerOnOwnRow(text);
                        }
                        if(!first) builder.append("\n\n[white]");
                        builder.append(UI.formatIcons(text));

                        first = false;
                    }
                }

                if(builder.length() == 0){
                    if(!player.team().activateUnitFactories()){
                        builder.append("[lightgray]").append(Core.bundle.format("rules.unitfactoryactivation.objective", "[accent]" + UI.formatTime((float)Math.max(state.rules.unitActivationDelay(player.team()) - state.tick, 0f)))).append("[white]\n");
                    }

                    if(!state.rules.waves && state.rules.attackMode){
                        int sum = Math.max(state.teams.present.sum(t -> t.team != player.team() ? t.cores.size : 0), 1);
                        builder.append(sum > 1 ? enemycsf.get(sum) : enemycf.get(sum));
                    }else if(!(state.afterGameOver && state.isCampaign())){
                        if(!state.rules.waves && state.isCampaign()){
                            builder.append("[lightgray]").append(Core.bundle.get("sector.curcapture"));
                        }else if(state.rules.waves){
                            ForkQoL.WaveBoardSummary board = currentWaveBoard();
                            builder.append(Core.bundle.format("wave", state.wave));
                            if(state.rules.winWave > 1 && state.rules.winWave >= state.wave){
                                builder.append("/").append(state.rules.winWave);
                            }
                            builder.append("[]");
                            if(board.hasBoss){
                                builder.append(" [scarlet]").append(Core.bundle.get("hud.wave.boss", "BOSS")).append("[]");
                            }

                            if(state.rules.waveTimer){
                                builder.append("\n[lightgray]").append(logic.isWaitingWave() ? Core.bundle.get("wave.waveInProgress") : ForkQoL.formatCompactWaveTimer(state.wavetime)).append("[]");
                            }else if(state.enemies == 0){
                                builder.append("\n[lightgray]").append(Core.bundle.get("hud.wave.waiting", "Waiting")).append("[]");
                            }

                            String hpLine = ForkQoL.formatWaveHpSummary(board.activeHp, board.nextHp);
                            if(!hpLine.isEmpty()){
                                builder.append("\n").append(hpLine);
                            }
                        }
                    }
                }
            }else{
                if(!player.team().activateUnitFactories()){
                    builder.append("[lightgray]").append(Core.bundle.format("rules.unitfactoryactivation.objective", "[accent]" + UI.formatTime((float)Math.max(state.rules.unitActivationDelay(player.team()) - state.tick, 0f)))).append("[white]\n");
                }

                if(!state.rules.waves && state.rules.attackMode){
                    int sum = Math.max(state.teams.present.sum(t -> t.team != player.team() ? t.cores.size : 0), 1);
                    builder.append(sum > 1 ? enemycsf.get(sum) : enemycf.get(sum));
                }else if(!(state.afterGameOver && state.isCampaign())){
                    if(!state.rules.waves && state.isCampaign()){
                        builder.append("[lightgray]").append(Core.bundle.get("sector.curcapture"));
                    }else if(state.rules.waves){
                        ForkQoL.WaveBoardSummary board = currentWaveBoard();
                        builder.append(Core.bundle.format("wave", state.wave));
                        if(state.rules.winWave > 1 && state.rules.winWave >= state.wave){
                            builder.append("/").append(state.rules.winWave);
                        }
                        builder.append("[]");
                        if(board.hasBoss){
                            builder.append(" [scarlet]").append(Core.bundle.get("hud.wave.boss", "BOSS")).append("[]");
                        }

                        if(state.rules.waveTimer){
                            builder.append("\n[lightgray]").append(logic.isWaitingWave() ? Core.bundle.get("wave.waveInProgress") : ForkQoL.formatCompactWaveTimer(state.wavetime)).append("[]");
                        }else if(state.enemies == 0){
                            builder.append("\n[lightgray]").append(Core.bundle.get("hud.wave.waiting", "Waiting")).append("[]");
                        }

                        String hpLine = ForkQoL.formatWaveHpSummary(board.activeHp, board.nextHp);
                        if(!hpLine.isEmpty()){
                            builder.append("\n").append(hpLine);
                        }
                    }
                }
            }

            if(!sameChars(builder, lastBriefWaveText)){
                lastBriefWaveText.setLength(0);
                lastBriefWaveText.append(builder);
                lastMeasuredBriefWaveWidth = measureBriefWaveWidth(builder);
            }
            float targetRight = lastMeasuredBriefWaveWidth;
            boolean hasRight = targetRight > 0.5f;
            boolean canSkip = canSkipWave();

            if(currentStatusRightWidth < 0f || hasRight != lastStatusHasRightText){
                currentStatusRightWidth = targetRight;
                pendingSmallerRightWidth = -1f;
                rightWidthShrinkTimer = 0f;
            }else if(targetRight > currentStatusRightWidth){
                currentStatusRightWidth = targetRight;
                pendingSmallerRightWidth = -1f;
                rightWidthShrinkTimer = 0f;
            }else if(targetRight < currentStatusRightWidth){
                if(Math.abs(targetRight - pendingSmallerRightWidth) < 0.5f){
                    rightWidthShrinkTimer += Time.delta / 60f;
                }else{
                    pendingSmallerRightWidth = targetRight;
                    rightWidthShrinkTimer = 0f;
                }
                if(rightWidthShrinkTimer >= 1.5f){
                    currentStatusRightWidth = targetRight;
                    rightWidthShrinkTimer = 0f;
                }
            }else{
                pendingSmallerRightWidth = -1f;
                rightWidthShrinkTimer = 0f;
            }

            float naturalStatusW = 6f + (canSkip ? 6f : 12f) + leftWidth + (hasRight ? 12f + currentStatusRightWidth + 4f : 0f);
            float naturalTotalW = naturalStatusW + (canSkip ? 40f : 0f);
            boolean sidebarEnabled = ForkQoL.isLeftSidebarActive();
            float minTotalW = sidebarEnabled ? LeftSidebarFragment.TOTAL_WIDTH : 0f;
            float targetExt = Math.max(0f, minTotalW - naturalTotalW);
            float sidebarW = (sidebarEnabled && ui != null && ui.sidebarfrag != null)
                ? ui.sidebarfrag.getCurrentVisibleWidth()
                : 0f;
            float effectiveTotalW = naturalTotalW + targetExt;
            boolean straightBottom = sidebarW > 1f && sidebarW > effectiveTotalW - 12f;

            if(lastAppliedRightWidth != currentStatusRightWidth || hasRight != lastStatusHasRightText || canSkip != lastStatusCanSkip
                || Math.abs(targetExt - lastHudExtWidth) > 0.05f || straightBottom != lastHudStraightBottom){
                lastAppliedRightWidth = currentStatusRightWidth;
                lastStatusHasRightText = hasRight;
                lastStatusCanSkip = canSkip;
                lastHudExtWidth = targetExt;
                lastHudStraightBottom = straightBottom;

                leftHostCell.width(leftWidth + targetExt);

                if(hasRight){
                    dividerCell.width(2f).padLeft(6f).padRight(4f);
                    dividerCell.get().visible = true;
                    lcell[0].width(currentStatusRightWidth).pad(4f, 2f, 4f, 2f);
                }else{
                    dividerCell.width(0f).padLeft(0f).padRight(0f);
                    dividerCell.get().visible = false;
                    lcell[0].width(0f).pad(0f);
                }

                table.background(canSkip ? Tex.wavepane : (straightBottom && squareStatusBg != null ? squareStatusBg : Tex.buttonEdge4));
                table.margin(4f, 6f, 10f, canSkip ? 6f : 12f);
                if(skipBtnCell != null){
                    skipBtnCell.width(canSkip ? 40f : 0f);
                    skipBtnCell.get().visible = canSkip;
                }
                if(skipBtnStyle != null && squareSkipUp != null){
                    skipBtnStyle.up = straightBottom ? squareSkipUp : buttonRight;
                    skipBtnStyle.over = straightBottom ? squareSkipOver : buttonRightOver;
                    skipBtnStyle.down = straightBottom ? squareSkipDown : buttonRightDown;
                    skipBtnStyle.disabled = straightBottom ? squareSkipDisabled : buttonRightDisabled;
                }
                table.invalidateHierarchy();
                if(wavesMainTable != null){
                    wavesMainTable.invalidateHierarchy();
                }
            }

            return builder;
        }).top().left().width(0f).pad(0f);

        table.row();

        //TODO nobody reads details anyway.
        /*
        table.clicked(() -> {
            if(state.rules.objectives.any()){
                StringBuilder text = new StringBuilder();

                boolean first = true;
                for(var obj : state.rules.objectives){
                    if(!obj.qualified()) continue;

                    String details = obj.details();
                    if(details != null){
                        if(!first) text.append('\n');
                        text.append(details);

                        first = false;
                    }
                }

                //TODO this, as said before, could be much better.
                ui.showInfo(text.toString());
            }
        });*/

        return table;
    }

    private void addInfoTable(Table table){
        table.name = "infotable";
        table.left();

        var count = new float[]{-1};
        table.table().update(t -> {
            if(player.unit() instanceof Payloadc payload){
                if(count[0] != payload.payloadUsed()){
                    t.clear();
                    payload.contentInfo(t, 8 * 2, 275f);
                    count[0] = payload.payloadUsed();
                }
            }else{
                count[0] = -1;
                t.clear();
            }
        }).growX().visible(() -> {
            boolean result = player.unit() instanceof Payloadc p && p.payloadUsed() > 0;
            if(!result) count[0] = -1f;
            return result;
        }).colspan(2);
    }

    private static Drawable makeSquareHudDrawable(Color borderColor, boolean leftBorder){
        return new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                float border = Scl.scl(4f);
                Draw.color(0f, 0f, 0f, 0.6f);
                Fill.crect(x, y, width, height);
                Draw.color(borderColor);
                // Bottom & right square borders matching vanilla wavepane/buttonEdge4
                Fill.crect(x, y, width, border);
                Fill.crect(x + width - border, y, border, height);
                if(leftBorder){
                    Fill.crect(x, y, border, height);
                }
                Draw.reset();
            }
        };
    }

    public float leftHudBottomInset(){
        if(wavesMainTable == null || !wavesMainTable.visible) return 120f;
        float h = wavesMainTable.getPrefHeight() / Math.max(0.01f, Scl.scl(1f));
        return Math.max(0f, h);
    }

    public float leftHudWidth(){
        if(wavesMainTable == null || !wavesMainTable.visible || statusBarTable == null) return 0f;
        return Math.max(0f, statusBarTable.getPrefWidth() / Math.max(0.01f, Scl.scl(1f)));
    }

    private boolean canSkipWave(){
        return ForkQoL.canSkipWave(
            state.rules.waves,
            state.rules.waveSending,
            (net.server() || player.admin) || !net.active(),
            state.enemies,
            spawner.isSpawning(),
            state.wave,
            state.rules.winWave,
            ForkQoL.multiWaveSkip
        );
    }

    public boolean shown() {
        return shown && !control.input.logicHideHud;
    }

}
