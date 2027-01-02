package mindustry.core;

import arc.*;
import arc.assets.loaders.TextureLoader.*;
import arc.files.*;
import arc.graphics.*;
import arc.graphics.Texture.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.entities.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.graphics.g3d.*;
import mindustry.maps.*;
import mindustry.type.*;
import mindustry.world.blocks.*;

import static arc.Core.*;
import static mindustry.Vars.*;

public class Renderer implements ApplicationListener{
    /** These are global variables, for headless access. Cached. */
    public static float laserOpacity = 0.5f, unitLaserOpacity = 1f, bridgeOpacity = 0.75f;

    public final BlockRenderer blocks = new BlockRenderer();
    public final FogRenderer fog = new FogRenderer();
    public final MinimapRenderer minimap = new MinimapRenderer();
    public final OverlayRenderer overlays = new OverlayRenderer();
    public final LightRenderer lights = new LightRenderer();
    public final Pixelator pixelator = new Pixelator();
    public final InstancedRenderer instanced = new InstancedRenderer();
    public PlanetRenderer planets;

    public @Nullable Bloom bloom;
    public @Nullable FrameBuffer backgroundBuffer;
    public FrameBuffer effectBuffer = new FrameBuffer();
    public boolean animateShields, animateWater, drawWeather = true, drawStatus, enableEffects, drawDisplays = true, drawLight = true, pixelate = false, showPings = true, showOtherBuildPlans = true;
    public float weatherAlpha;
    /** minZoom = zooming out, maxZoom = zooming in, used by cutscenes */
    public float minZoom = 1.5f, maxZoom = 6f;

    /** minZoom = zooming out, maxZoom = zooming in, used by actual gameplay zoom and regulated by settings **/
    public float minZoomInGame = 0.5f, maxZoomInGame = 6f;
    public Seq<EnvRenderer> envRenderers = new Seq<>();
    public ObjectMap<String, Runnable> customBackgrounds = new ObjectMap<>();
    public TextureRegion[] bubbles = new TextureRegion[16], splashes = new TextureRegion[12];
    public TextureRegion[][] fluidFrames;

    //currently landing core, null if there are no cores or it has finished landing.
    private @Nullable LaunchAnimator launchAnimator;
    private Color clearColor = new Color(0f, 0f, 0f, 1f);
    public float
    //target camera scale that is lerp-ed to
    targetscale = Scl.scl(4),
    //current actual camera scale
    camerascale = targetscale,
    //starts at coreLandDuration, ends at 0. if positive, core is landing.
    landTime,
    //intensity for screen shake
    shakeIntensity,
    //reduction rate of screen shake
    shakeReduction,
    //current duration of screen shake
    shakeTime;
    //for landTime > 0: if true, core is currently *launching*, otherwise landing.
    private boolean launching;
    private Vec2 camShakeOffset = new Vec2();
    private int glErrors;
    private int glErrorCheckBudget = 6;

    public float shakeOffsetX(){
        return camShakeOffset.x;
    }

    public float shakeOffsetY(){
        return camShakeOffset.y;
    }

    public Renderer(){
        camera = new Camera();
        Shaders.init();

        Events.on(ResetEvent.class, e -> {
            shakeTime = shakeIntensity = shakeReduction = 0f;
            camShakeOffset.setZero();
            glErrorCheckBudget = 6;
            DamagePopupRenderer.clear();
            Effect.resetDedup();
        });
        Events.on(WorldLoadEvent.class, e -> {
            glErrorCheckBudget = 6;
        });
    }

    public void shake(float intensity, float duration){
        shakeIntensity = Math.max(shakeIntensity, Mathf.clamp(intensity, 0, 100));
        shakeTime = Math.max(shakeTime, duration);
        shakeReduction = shakeIntensity / shakeTime;
    }

    public void addEnvRenderer(int mask, Runnable render){
        envRenderers.add(new EnvRenderer(mask, render));
    }

    public void addCustomBackground(String name, Runnable render){
        customBackgrounds.put(name, render);
    }

    @Override
    public void init(){
        planets = new PlanetRenderer();

        if(settings.getBool("bloom", true)){
            setupBloom();
        }

        EnvRenderers.init();
        for(int i = 0; i < bubbles.length; i++) bubbles[i] = atlas.find("bubble-" + i);
        for(int i = 0; i < splashes.length; i++) splashes[i] = atlas.find("splash-" + i);

        loadFluidFrames();

        Events.on(ClientLoadEvent.class, e -> {
            loadFluidFrames();
        });

        assets.load("sprites/clouds.png", Texture.class).loaded = t -> {
            t.setWrap(TextureWrap.repeat);
            t.setFilter(TextureFilter.linear);
        };

        Events.on(WorldLoadEvent.class, e -> {
            DamagePopupRenderer.clear();
            Effect.resetDedup();
            //reset background buffer on every world load, so it can be re-cached first render
            if(backgroundBuffer != null){
                backgroundBuffer.dispose();
                backgroundBuffer = null;
            }
        });
    }

    public void loadFluidFrames(){
        fluidFrames = new TextureRegion[2][Liquid.animationFrames];

        String[] fluidTypes = {"liquid", "gas"};

        for(int i = 0; i < fluidTypes.length; i++){

            for(int j = 0; j < Liquid.animationFrames; j++){
                fluidFrames[i][j] = atlas.find("fluid-" + fluidTypes[i] + "-" + j);
            }
        }
    }

    public TextureRegion[][] getFluidFrames(){
        if(fluidFrames == null || fluidFrames[0][0].texture.isDisposed()){
            loadFluidFrames();
        }
        return fluidFrames;
    }

    @Override
    public void update(){
        PerfCounter.render.begin();
        boolean prof = MultiCoreConfig.profileRender;
        long frameStart = System.nanoTime();
        if(prof) RenderProfiler.beginFrame();
        Color.white.set(1f, 1f, 1f, 1f);

        float baseTarget = targetscale;

        if(control.input.logicCutscene){
            baseTarget = Mathf.lerp(minZoom, maxZoom, control.input.logicCutsceneZoom);
        }

        float dest = Mathf.clamp(baseTarget, minScale(), maxScale());
        camerascale = Mathf.lerpDelta(camerascale, dest, 0.1f);
        if(Mathf.equal(camerascale, dest, 0.001f)) camerascale = dest;
        unitLaserOpacity = settings.getInt("unitlaseropacity") / 100f;
        laserOpacity = settings.getInt("lasersopacity") / 100f;
        bridgeOpacity = settings.getInt("bridgeopacity") / 100f;
        animateWater = settings.getBool("animatedwater"); //TODO: rename to animatedSurfaces or something
        animateShields = animateWater; //vestigial: TODO, remove
        drawStatus = settings.getBool("blockstatus");
        enableEffects = settings.getBool("effects");
        drawDisplays = !settings.getBool("hidedisplays");
        ForkQoL.syncFromSettingsThrottled(Time.delta / 60f);
        maxZoomInGame = settings.getFloat("maxzoomingamemultiplier", 1) * maxZoom * ForkQoL.maxZoomMult;
        minZoomInGame = (minZoom / settings.getFloat("minzoomingamemultiplier", 1)) * ForkQoL.minZoomMult;
        drawLight = settings.getBool("drawlight", true);
        showPings = settings.getBool("showpings", true);
        showOtherBuildPlans = settings.getBool("showotherbuildplans", true);
        pixelate = settings.getBool("pixelate");

        //don't bother drawing landing animation if core is null
        if(launchAnimator == null) landTime = 0f;
        if(landTime > 0){
            if(!state.isPaused()) launchAnimator.updateLaunch();

            weatherAlpha = 0f;
            camerascale = launchAnimator.zoomLaunch();

            if(!state.isPaused()) landTime -= Time.delta;
        }else{
            weatherAlpha = Mathf.lerpDelta(weatherAlpha, 1f, 0.08f);
        }

        if(launchAnimator != null && landTime <= 0f){
            launchAnimator.endLaunch();
            launchAnimator = null;
        }

        camera.width = graphics.getWidth() / camerascale;
        camera.height = graphics.getHeight() / camerascale;

        Lod.update();

        // Always enforce full backbuffer GL viewport at the top of each frame (especially Main Menu,
        // where MenuRenderer and Scene.draw do not reset glViewport after startup/borderless transitions).
        if(graphics.getBackBufferWidth() > 0 && graphics.getBackBufferHeight() > 0){
            Gl.viewport(0, 0, graphics.getBackBufferWidth(), graphics.getBackBufferHeight());
        }

        if(state.isMenu()){
            landTime = 0f;
            graphics.clear(Color.black);
        }else{
            RenderProfiler.time(RenderProfiler.S_MINIMAP, minimap::update);

            if(shakeTime > 0){
                float intensity = shakeIntensity * (settings.getInt("screenshake", 4) / 4f) * 0.75f;
                camShakeOffset.setToRandomDirection().scl(Mathf.random(intensity));
                camera.position.add(camShakeOffset);
                shakeIntensity -= shakeReduction * Time.delta;
                shakeTime -= Time.delta;
                shakeIntensity = Mathf.clamp(shakeIntensity, 0f, 100f);
            }else{
                camShakeOffset.setZero();
                shakeIntensity = 0f;
            }

            boolean swappedInterp = false;
            if(!state.isPaused() && !state.isEditor() && logic != null
                && (logic.tickPacer.isSlicingActive() || logic.tickPacer.isTickInFlight())
                && logic.renderInterpolator.hasSnapshot()){
                float interpAlpha = logic.tickPacer.computeRenderAlpha(System.nanoTime());
                logic.renderInterpolator.beginRender(interpAlpha);
                swappedInterp = true;
            }

            try{
                if(renderer.pixelate){
                    pixelator.drawPixelate();
                }else{
                    draw();
                }
                if(!state.isEditor() && ui != null && ui.sidebarfrag != null){
                    ui.sidebarfrag.renderVisibleStickerViewports(this);
                }
            }finally{
                if(swappedInterp){
                    logic.renderInterpolator.endRender();
                }
                camera.position.sub(camShakeOffset);
                camShakeOffset.setZero();
            }
        }

        //glGetError forces a synchronous CPU-GPU pipeline stall; only poll briefly after startup/world-load or when debuggl is enabled
        if((glErrorCheckBudget > 0 || settings.getBool("debuggl", false)) && glErrors < maxGlErrors && graphics.getFrameId() % 10 == 0){
            if(glErrorCheckBudget > 0) glErrorCheckBudget--;
            long tg = prof ? System.nanoTime() : 0L;
            int error = Gl.getError();
            if(error != Gl.noError){
                String message = switch(error){
                    case Gl.invalidValue -> "invalid value";
                    case Gl.invalidOperation -> "invalid operation";
                    case Gl.invalidFramebufferOperation -> "invalid framebuffer operation";
                    case Gl.invalidEnum -> "invalid enum";
                    case Gl.outOfMemory -> "out of memory";
                    default -> "unknown error (" + error + ")";
                };

                Log.err("[GL] Error: @", message);
                glErrors ++;
            }
            if(prof) RenderProfiler.add(RenderProfiler.S_GLERR, System.nanoTime() - tg);
        }

        long totalRenderNs = System.nanoTime() - frameStart;
        if(logic != null && !state.isMenu() && !state.isPaused()){
            logic.tickPacer.recordDrawTimeNs(totalRenderNs);
        }
        if(prof) RenderProfiler.endFrame(totalRenderNs);
        PerfCounter.render.end();
    }

    public void updateAllDarkness(){
        blocks.updateDarkness();
        minimap.updateAll();
    }

    /** @return whether a launch/land cutscene is playing. */
    public boolean isCutscene(){
        return landTime > 0;
    }

    public float landScale(){
        return landTime > 0 ? camerascale : 1f;
    }

    @Override
    public void dispose(){
        instanced.dispose();
        if(lights != null) lights.dispose();
        if(overlays != null) overlays.dispose();
        if(ui != null && ui.sidebarfrag != null) ui.sidebarfrag.disposeStickerViewports();
        Events.fire(new DisposeEvent());
    }

    private final Mat stickerOldProj = new Mat(), stickerOldTrans = new Mat();

    /**
     * Renders a lightweight live mini-camera view of the world into an offscreen FrameBuffer
     * for viewable in-sticker viewports (skips Bloom/Pixelator/UI, preserves main camera &amp; matrices).
     */
    public void renderStickerViewport(FrameBuffer fbo, @Nullable mindustry.ui.Displayable target, float worldX, float worldY, float zoom, @Nullable Color accent){
        if(fbo == null || world == null || world.tiles == null || blocks == null) return;
        float oldCamX = camera.position.x, oldCamY = camera.position.y;
        float oldCamW = camera.width, oldCamH = camera.height;
        stickerOldProj.set(Draw.proj());
        stickerOldTrans.set(Draw.trans());
        boolean oldLodDisable = Lod.disable;
        boolean oldAnimateWater = animateWater;
        boolean oldAnimateShields = animateShields;

        // Prepare unit silhouette mask BEFORE binding fbo so unitOutlineFbo.end() never unbinds fbo.
        boolean unitMaskReady = target != null && accent != null && overlays != null && overlays.prepareUnitOutlineMask(target);
        boolean scissorWasEnabled = Core.gl != null && Core.gl.glIsEnabled(Gl.scissorTest);

        instanced.pushSuppress();
        try{
            float aspect = (float)fbo.getHeight() / Math.max(1, fbo.getWidth());
            float viewW = 180f / Mathf.clamp(zoom, 0.45f, 3.0f);
            float viewH = viewW * aspect;
            camera.position.set(worldX, worldY);
            camera.width = viewW;
            camera.height = viewH;
            camera.update();

            Lod.updateScale(fbo.getWidth() / Math.max(1f, viewW));
            // Keep all draws inside the sticker FBO without full-screen effectBuffer passes:
            // disabling animateWater & animateShields cleanly uses textured liquids plus translucent
            // shields and build beams (instead of full-opacity shader mask silhouettes).
            animateWater = false;
            animateShields = false;

            if(scissorWasEnabled) Gl.disable(Gl.scissorTest);
            fbo.begin(clearColor);
            Draw.reset();
            Draw.proj(camera);
            Draw.sort(true);

            blocks.invalidateViewCache();
            blocks.processBlocks();

            Draw.draw(Layer.background, this::drawBackground);
            Draw.draw(Layer.floor, blocks.floor::drawFloor);
            Draw.draw(Layer.block - 1, blocks::drawShadows);
            Draw.draw(Layer.block - 0.09f, () -> {
                blocks.floor.beginDraw();
                blocks.floor.drawLayer(CacheLayer.walls);
            });
            Draw.drawRange(Layer.blockBuilding, () -> Draw.shader(Shaders.blockbuild, true), Draw::shader);
            if(enableDarkness){
                Draw.draw(Layer.darkness, blocks::drawDarkness);
            }
            blocks.drawBlocks();

            Groups.draw.draw(d -> {
                if(d != null) mindustry.mod.ModFaultQuarantine.runEntityDraw(d);
            });

            if(target != null && accent != null && overlays != null){
                Draw.draw(Layer.overlayUI, () -> {
                    overlays.drawPreparedStickerTargetHighlight(target, accent, unitMaskReady);
                });
            }

            Draw.flush();
            Draw.sort(false);
            fbo.end();
        }finally{
            instanced.popSuppress();
            if(scissorWasEnabled) Gl.enable(Gl.scissorTest);
            animateWater = oldAnimateWater;
            animateShields = oldAnimateShields;
            camera.position.set(oldCamX, oldCamY);
            camera.width = oldCamW;
            camera.height = oldCamH;
            camera.update();
            blocks.invalidateViewCache();
            Lod.disable = oldLodDisable;
            Lod.update();
            Draw.proj(stickerOldProj);
            Draw.trans(stickerOldTrans);
            Draw.reset();
        }
    }

    public void renderStickerViewport(FrameBuffer fbo, float worldX, float worldY, float zoom, @Nullable Color accent){
        renderStickerViewport(fbo, null, worldX, worldY, zoom, accent);
    }

    @Override
    public void resume(){
        if(settings.getBool("bloom") && bloom != null){
            bloom.resume();
        }
    }

    void setupBloom(){
        try{
            if(bloom != null){
                bloom.dispose();
                bloom = null;
            }
            bloom = new Bloom(true);
        }catch(Throwable e){
            settings.put("bloom", false);
            ui.showErrorMessage("@error.bloom");
            Log.err(e);
        }
    }

    public void toggleBloom(boolean enabled){
        if(enabled){
            if(bloom == null){
                setupBloom();
            }
        }else{
            if(bloom != null){
                bloom.dispose();
                bloom = null;
            }
        }
    }

    public void draw(){
        Events.fire(Trigger.preDraw);
        MapPreviewLoader.checkPreviews();

        camera.update();

        if(Float.isNaN(camera.position.x) || Float.isNaN(camera.position.y)){
            camera.position.set(player);
        }

        graphics.clear(clearColor);
        Draw.reset();

        if(animateWater || animateShields){
            effectBuffer.resize(graphics.getWidth(), graphics.getHeight());
        }

        Draw.proj(camera);

        blocks.checkChanges();
        blocks.processBlocks();

        Draw.sort(true);
        if(Core.batch instanceof TrackedSpriteBatch tsb){
            tsb.resetLayerTracking();
        }
        instanced.beginFrame();
        if(!state.isPaused()) Effect.beginFrame();

        Events.fire(Trigger.draw);
        MapPreviewLoader.checkPreviews();

        if(renderer.pixelate){
            pixelator.register();
        }

        Draw.draw(Layer.background, this::drawBackground);
        Draw.draw(Layer.floor, () -> RenderProfiler.time(RenderProfiler.S_FLOOR, blocks.floor::drawFloor));
        Draw.draw(Layer.block - 1, () -> RenderProfiler.time(RenderProfiler.S_FLOOR, blocks::drawShadows));
        Draw.draw(Layer.block - 0.09f, () -> RenderProfiler.time(RenderProfiler.S_FLOOR, () -> {
            blocks.floor.beginDraw();
            blocks.floor.drawLayer(CacheLayer.walls);
        }));

        Draw.drawRange(Layer.blockBuilding, () -> {
            if(!(Core.batch instanceof TrackedSpriteBatch tsb) || tsb.hasBlockBuildDraw){
                Draw.shader(Shaders.blockbuild, true);
            }
        }, () -> {
            if(!(Core.batch instanceof TrackedSpriteBatch tsb) || tsb.hasBlockBuildDraw){
                Draw.shader();
            }
        });

        //render all matching environments
        for(var renderer : envRenderers){
            if((renderer.env & state.rules.env) == renderer.env){
                renderer.renderer.run();
            }
        }

        //draw objective markers
        float scaleFactor = 4f / renderer.getDisplayScale();
        state.rules.objectives.eachRunning(obj -> {
            for(var marker : obj.markers){
                if(marker.world != -1){
                    marker.draw(marker.autoscale ? scaleFactor : 1);
                }
            }
        });

        for(var marker : state.markers.worldMarkers){
            marker.draw(marker.autoscale ? scaleFactor : 1);
        }
        Draw.reset();

        lights.add(() -> {
            state.rules.objectives.eachRunning(obj -> {
                for(var marker : obj.markers){
                    if(marker.light != -1){
                        marker.drawLight(marker.autoscale ? scaleFactor : 1);
                    }
                }
            });

            for(var marker : state.markers.lightMarkers){
                marker.drawLight(marker.autoscale ? scaleFactor : 1);
            }

            Draw.reset();
        });

        if(state.rules.lighting && drawLight){
            Draw.draw(Layer.light, () -> RenderProfiler.time(RenderProfiler.S_POST, lights::draw));
        }

        if(enableDarkness){
            Draw.draw(Layer.darkness, () -> RenderProfiler.time(RenderProfiler.S_POST, blocks::drawDarkness));
        }

        if(bloom != null){
            int bloomDiv = ForkQoL.bloomResolutionDivisor();
            int blurDiv = Math.max(1, 4 / bloomDiv);
            int capW = Math.max(4, graphics.getWidth() / bloomDiv);
            int capH = Math.max(4, graphics.getHeight() / bloomDiv);
            bloom.resize(capW, capH, blurDiv);
            if(bloom.buffer().getWidth() != capW || bloom.buffer().getHeight() != capH){
                bloom.buffer().resize(capW, capH);
            }
            bloom.setBloomIntensity(settings.getInt("bloomintensity", 6) / 4f + 1f);
            bloom.blurPasses = settings.getInt("bloomblur", 1);
            Draw.draw(Layer.bullet - 0.02f, () -> RenderProfiler.time(RenderProfiler.S_POST, bloom::capture));
            Draw.draw(Layer.effect + 0.02f, () -> RenderProfiler.time(RenderProfiler.S_POST, bloom::render));
        }

        control.input.drawCommanded();

        Draw.draw(Layer.plans, overlays::drawBottom);

        if(animateShields && Shaders.shield != null){
            Draw.drawRange(Layer.shields, 1f, () -> {
                if(!(Core.batch instanceof TrackedSpriteBatch tsb) || tsb.hasShieldDraw){
                    RenderProfiler.time(RenderProfiler.S_POST, () -> effectBuffer.begin(Color.clear));
                }
            }, () -> {
                if(!(Core.batch instanceof TrackedSpriteBatch tsb) || tsb.hasShieldDraw){
                    RenderProfiler.time(RenderProfiler.S_POST, () -> {
                        effectBuffer.end();
                        effectBuffer.blit(Shaders.shield);
                    });
                }
            });

            Draw.drawRange(Layer.buildBeam, 1f, () -> {
                if(!(Core.batch instanceof TrackedSpriteBatch tsb) || tsb.hasBuildBeamDraw){
                    RenderProfiler.time(RenderProfiler.S_POST, () -> effectBuffer.begin(Color.clear));
                }
            }, () -> {
                if(!(Core.batch instanceof TrackedSpriteBatch tsb) || tsb.hasBuildBeamDraw){
                    RenderProfiler.time(RenderProfiler.S_POST, () -> {
                        effectBuffer.end();
                        effectBuffer.blit(Shaders.buildBeam);
                    });
                }
            });
        }

        Draw.reset();

        if(ForkQoL.hasAnyWorldOverlay()) Draw.draw(Layer.overlayUI - 1f, ForkOverlayRenderer::draw);
        if(ForkQoL.damagePopup) Draw.draw(Layer.overlayUI - 0.5f, DamagePopupRenderer::draw);
        Draw.draw(Layer.overlayUI, overlays::drawTop);
        if(state.rules.fog){
            Draw.draw(Layer.fogOfWar, () -> RenderProfiler.time(RenderProfiler.S_POST, fog::drawFog));
        }
        Draw.draw(Layer.space, () -> {
            if(launchAnimator == null || landTime <= 0f) return;
            launchAnimator.drawLaunch();
        });
        if(launchAnimator != null){
            Draw.z(Layer.space);
            launchAnimator.drawLaunchGlobalZ();
            Draw.reset();
        }

        Events.fire(Trigger.drawOver);
        blocks.drawBlocks();

        if(MultiCoreConfig.profileRender){
            Groups.draw.draw(d -> {
                long td = System.nanoTime();
                mindustry.mod.ModFaultQuarantine.runEntityDraw(d);
                long dt = System.nanoTime() - td;
                if(d instanceof Unit){
                    RenderProfiler.add(RenderProfiler.S_UNIT, dt);
                    RenderProfiler.count(RenderProfiler.C_UNITS, 1);
                }else if(d instanceof Bullet){
                    RenderProfiler.add(RenderProfiler.S_BULLET, dt);
                    RenderProfiler.count(RenderProfiler.C_BULLETS, 1);
                }else if(d instanceof EffectState){
                    RenderProfiler.add(RenderProfiler.S_FX, dt);
                    RenderProfiler.count(RenderProfiler.C_FX, 1);
                }else{
                    RenderProfiler.add(RenderProfiler.S_OTH_DRAW, dt);
                }
            });
        }else{
            Groups.draw.draw(mindustry.mod.ModFaultQuarantine::runEntityDraw);
        }

        if(settings.getBool("drawhitboxes")){
            DebugCollisionRenderer.draw();
        }

        Draw.reset();
        instanced.endFrame();
        if(MultiCoreConfig.profileRender){
            long tf = System.nanoTime();
            Draw.flush();
            Draw.sort(false);
            RenderProfiler.add(RenderProfiler.S_FLUSH, System.nanoTime() - tf);
            if(Core.batch instanceof TrackedSpriteBatch tsb){
                RenderProfiler.setCount(RenderProfiler.C_SB, tsb.spriteDraws);
                RenderProfiler.setCount(RenderProfiler.C_RUN, tsb.runnableDraws);
            }
        }else{
            Draw.flush();
            Draw.sort(false);
        }

        if(!disableUI){
            boolean drewSticker = overlays.drawStickerSpectatedHighlight();
            if(ui != null && ui.sidebarfrag != null && ui.sidebarfrag.hasAnyActiveWatchlistTarget()){
                drewSticker |= ui.sidebarfrag.drawStickerWorldHighlights(overlays);
            }
            if(drewSticker){
                Draw.flush();
            }
        }

        Events.fire(Trigger.postDraw);
    }

    protected void drawBackground(){
        //draw background only if there is no planet background with a skybox
        if(state.rules.backgroundTexture != null && (state.rules.planetBackground == null || !state.rules.planetBackground.drawSkybox)){
            if(!assets.isLoaded(state.rules.backgroundTexture, Texture.class)){
                var file = assets.getFileHandleResolver().resolve(state.rules.backgroundTexture);

                //don't draw invalid/non-existent backgrounds.
                if(!file.exists() || !file.extEquals("png")){
                    return;
                }

                var desc = assets.load(state.rules.backgroundTexture, Texture.class, new TextureParameter(){{
                    wrapU = wrapV = TextureWrap.mirroredRepeat;
                    magFilter = minFilter = TextureFilter.linear;
                }});

                assets.finishLoadingAsset(desc);
            }

            Texture tex = assets.get(state.rules.backgroundTexture, Texture.class);
            Tmp.tr1.set(tex);
            Tmp.tr1.u = 0f;
            Tmp.tr1.v = 0f;

            float ratio = camera.width / camera.height;
            float size = state.rules.backgroundScl;

            Tmp.tr1.u2 = size;
            Tmp.tr1.v2 = size / ratio;

            float sx = 0f, sy = 0f;

            if(!Mathf.zero(state.rules.backgroundSpeed)){
                sx = (camera.position.x) / state.rules.backgroundSpeed;
                sy = (camera.position.y) / state.rules.backgroundSpeed;
            }

            Tmp.tr1.scroll(sx + state.rules.backgroundOffsetX, -sy + state.rules.backgroundOffsetY);

            Draw.rect(Tmp.tr1, camera.position.x, camera.position.y, camera.width, camera.height);
        }

        if(state.rules.planetBackground != null){
            int size = Math.max(graphics.getWidth(), graphics.getHeight());

            boolean resized = false;
            if(backgroundBuffer == null){
                resized = true;
                backgroundBuffer = new FrameBuffer(size, size);
            }

            if(resized || backgroundBuffer.resizeCheck(size, size)){
                backgroundBuffer.begin(Color.clear);

                var params = state.rules.planetBackground;

                //override some values
                params.viewW = size;
                params.viewH = size;
                params.alwaysDrawAtmosphere = true;
                params.drawUi = false;

                planets.render(params);

                backgroundBuffer.end();
            }

            float drawSize = Math.max(camera.width, camera.height);
            Draw.rect(Draw.wrap(backgroundBuffer.getTexture()), camera.position.x, camera.position.y, drawSize, -drawSize);
        }

        if(state.rules.customBackgroundCallback != null && customBackgrounds.containsKey(state.rules.customBackgroundCallback)){
            customBackgrounds.get(state.rules.customBackgroundCallback).run();
        }
    }

    public void scaleCamera(float amount){
        targetscale *= (amount / 4) + 1;
        clampScale();
    }

    public void clampScale(){
        targetscale = Mathf.clamp(targetscale, minScale(), maxScale());
    }

    public float getDisplayScale(){
        return camerascale;
    }

    public float minScale(){
        return control.input.logicCutscene ? Scl.scl(minZoom) : Scl.scl(minZoomInGame);
    }

    public float maxScale(){
        return (float)(control.input.logicCutscene ? Mathf.round(Scl.scl(maxZoom)) : Mathf.round(Scl.scl(maxZoomInGame)));
    }

    public float getScale(){
        return targetscale;
    }

    public void setScale(float scl){
        targetscale = scl;
        clampScale();
    }

    public boolean isLaunching(){
        return launching;
    }

    public float getLandTime(){
        return landTime;
    }

    public float getLandTimeIn(){
        if(launchAnimator == null) return 0f;
        float fin = landTime / launchAnimator.launchDuration();
        if(!launching) fin = 1f - fin;
        return fin;
    }

    public void showLanding(LaunchAnimator landCore){
        this.launchAnimator = landCore;
        launching = false;
        landTime = landCore.launchDuration();

        landCore.beginLaunch(false);
        camerascale = landCore.zoomLaunch();
    }

    public void showLaunch(LaunchAnimator landCore){
        control.input.config.hideConfig();
        control.input.planConfig.hide();
        control.input.inv.hide();

        this.launchAnimator = landCore;
        launching = true;
        landTime = landCore.launchDuration();

        landCore.beginLaunch(true);
    }

    public void takeMapScreenshot(){
        int w = world.width() * tilesize, h = world.height() * tilesize;
        int memory = w * h * 4 / 1024 / 1024;

        if(Vars.checkScreenshotMemory && memory >= (mobile ? 65 : 120)){
            ui.showInfo("@screenshot.invalid");
            return;
        }

        try{
            Lod.disable = true;
            FrameBuffer buffer = new FrameBuffer(w, h);

            drawWeather = false;
            float vpW = camera.width, vpH = camera.height, px = camera.position.x, py = camera.position.y;
            disableUI = true;
            camera.width = w;
            camera.height = h;
            camera.position.x = w / 2f + tilesize / 2f;
            camera.position.y = h / 2f + tilesize / 2f;
            buffer.begin(Color.clear);
            draw();
            Draw.flush();
            byte[] lines = ScreenUtils.getFrameBufferPixels(0, 0, w, h, true);
            buffer.end();
            disableUI = false;
            camera.width = vpW;
            camera.height = vpH;
            camera.position.set(px, py);
            drawWeather = true;
            buffer.dispose();

            mainExecutor.submit(() -> {
                for(int i = 0; i < lines.length; i += 4){
                    lines[i + 3] = (byte)255;
                }
                Pixmap fullPixmap = new Pixmap(w, h);
                Buffers.copy(lines, 0, fullPixmap.pixels, lines.length);
                Fi file = screenshotDirectory.child("screenshot-" + Time.millis() + ".png");
                PixmapIO.writePng(file, fullPixmap);
                fullPixmap.dispose();
                app.post(() -> ui.showInfoFade(bundle.format("screenshot", file.toString())));
            });
        }catch(Throwable e){
            Log.err(e);
            Vars.ui.showException("@screenshot.error", e);
        }finally{
            Lod.disable = false;
        }

    }

    public static class EnvRenderer{
        /** Environment bitmask; must match env exactly when and-ed. */
        public final int env;
        /** Rendering callback. */
        public final Runnable renderer;

        public EnvRenderer(int env, Runnable renderer){
            this.env = env;
            this.renderer = renderer;
        }
    }

}
