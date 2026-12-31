package mindustry.ui;

import arc.*;
import arc.files.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.gen.*;
import mindustry.graphics.*;

import static mindustry.Vars.*;

/**
 * Procedural MindustryS "S" emblem renderer, live title-screen < MINDUSTRY S > lockup compositor
 * (including smooth diagonal light-sweep Rolling material showcase), live taskbar icon composer,
 * and real-time in-game Logo Studio UI.
 */
public final class MindustrySBranding{
    public static final String MATERIAL_ROLLING = "rolling";
    public static final String ROLLING_ICON_MATERIAL = "machined";

    /** The 9 renderable physical surface materials (cycled in order when Rolling is active). */
    public static final String[] RENDER_MATERIAL_IDS = {
        "obsidian", "glass", "frosted", "machined", "brushed", "pcb", "crystal", "carbon", "flat"
    };
    public static final String[] RENDER_MATERIAL_NAMES = {
        "Obsidian (Lit)", "Colored Glass", "Frosted Glass", "Machined Alloy",
        "Brushed Metal", "Etched PCB", "Faceted Crystal", "Carbon Armor", "Flat Matte"
    };

    /** All 10 selectable material options in the UI (Rolling + the 9 static materials). */
    public static final String[] MATERIAL_IDS = {
        MATERIAL_ROLLING, "obsidian", "glass", "frosted", "machined", "brushed", "pcb", "crystal", "carbon", "flat"
    };
    public static final String[] MATERIAL_NAMES = {
        "Rolling (Auto)", "Obsidian (Lit)", "Colored Glass", "Frosted Glass", "Machined Alloy",
        "Brushed Metal", "Etched PCB", "Faceted Crystal", "Carbon Armor", "Flat Matte"
    };

    public static final String[] WIRE_MODES = {
        "mt3", "mt2", "clean"
    };
    public static final String[] WIRE_MODE_NAMES = {
        "3-Thread", "2-Thread", "Clean"
    };

    public static final String[] WIRE_FINISHES = {
        "engraved", "embossed", "flat"
    };
    public static final String[] WIRE_FINISH_NAMES = {
        "Engraved", "Embossed", "Flat"
    };

    public static final String[] RECIPE_IDS = {
        "mono", "dichroic", "comp", "darkcore"
    };
    public static final String[] RECIPE_NAMES = {
        "Tone-on-Tone", "Dichroic", "Complementary", "Dark Core"
    };

    public static final Preset[] PRESETS = {
        new Preset("amber",    "Surge Gold",        0xffd37f, 0xcc8257, 0xe0ab56),
        new Preset("emerald",  "Deep Beryllium",    0x28b885, 0x146649, 0x1b9468),
        new Preset("mint",     "Mint Pulse",        0x6ee7b7, 0x2a8a67, 0x44bd8e),
        new Preset("cyan",     "Cryo Cyan",         0x4fc3f7, 0x1e6b99, 0x2ba2d6),
        new Preset("cobalt",   "Cobalt Sapphire",   0x447cf7, 0x1e3e91, 0x2b5fd1),
        new Preset("violet",   "Phase Violet",      0x9566ff, 0x512da8, 0x7646db),
        new Preset("crimson",  "Performance Red",   0xee4e57, 0x94212a, 0xc9343d),
        new Preset("copper",   "Industrial Copper", 0xe08955, 0x8f4824, 0xbd6737),
        new Preset("obsidian", "Obsidian Titanium", 0x252c38, 0x131720, 0x3e4a5e),
        new Preset("white",    "Titanium White",    0xf4f6fa, 0x9a9fa8, 0xcdd5df)
    };

    public static final int VANILLA_OUTLINE_RGB = 0x444444;
    private static final float K45 = (float)(Math.sqrt(2.0) - 1.0);

    // Rolling showcase timing (seconds)
    public static final float ROLL_HOLD_SEC = 5.0f;
    public static final float ROLL_TRANSITION_SEC = 0.85f;

    // Exact crop bounds inside vanilla 768x107 sprites/logo.png
    private static final int LOGO_FULL_W = 768;
    private static final int LOGO_FULL_H = 107;
    private static final int LOGO_LEFT_W = 726;
    private static final int LOGO_RCHEV_X = 722;
    private static final int LOGO_RCHEV_W = 46;
    private static final int S_DEPTH_W = 86;
    private static final int S_DEPTH_H = 107;
    private static final int S_PLANAR_W = 86;
    private static final int S_PLANAR_H = 96;

    // Settings state (persisted under mdts.logo.*)
    public static boolean iconPlanar = true;
    public static boolean liveWindowIcon = true;
    public static String materialId = MATERIAL_ROLLING;
    public static String wireMode = "mt3";
    public static String wireFinish = "engraved";
    public static String presetId = "amber";
    public static String recipeId = "mono";
    public static float glassAlpha = 0.46f;
    public static int mainColorRgb = 0xffd37f;
    public static int faceRgb = 0xffd37f;
    public static int extrudeRgb = 0xcc8257;
    public static int wireRgb = 0xe0ab56;

    private static boolean initialized = false;
    private static boolean dirty = true;

    // Rolling transition state (active only while materialId == MATERIAL_ROLLING on Main Menu)
    private static int rollIndex = 0;
    private static float rollTimer = 0f;
    private static boolean rollTransitioning = false;
    private static Pixmap rollFromPix;
    private static Pixmap rollToPix;
    private static Pixmap rollBlendPix;

    // Cached CPU templates (loaded once lazily)
    private static Pixmap templateS;
    private static Pixmap templateVanillaIcon;

    // Cached GPU textures & regions
    private static TextureRegion logoLeftRegion;
    private static TextureRegion logoRchevRegion;
    private static Texture titleSTex;
    private static TextureRegion titleSRegion;
    private static Texture iconPreviewTex;
    private static TextureRegion iconPreviewRegion;
    private static Texture vanillaIconTex;
    private static TextureRegion vanillaIconRegion;

    private MindustrySBranding(){}

    public static final class Preset{
        public final String id, name;
        public final int face, extrude, wire;

        public Preset(String id, String name, int face, int extrude, int wire){
            this.id = id;
            this.name = name;
            this.face = face;
            this.extrude = extrude;
            this.wire = wire;
        }
    }

    public static final class Palette{
        public int face, extrude, wire, outline;

        public Palette(int face, int extrude, int wire, int outline){
            this.face = face;
            this.extrude = extrude;
            this.wire = wire;
            this.outline = outline;
        }
    }

    public static void loadSettings(){
        if(Core.settings == null) return;
        iconPlanar = Core.settings.getBool("mdts.logo.iconplanar", true);
        liveWindowIcon = Core.settings.getBool("mdts.logo.livewinicon", true);
        materialId = sanitize(Core.settings.getString("mdts.logo.material", MATERIAL_ROLLING), MATERIAL_IDS, MATERIAL_ROLLING);
        wireMode = sanitize(Core.settings.getString("mdts.logo.wiremode", "mt3"), WIRE_MODES, "mt3");
        wireFinish = sanitize(Core.settings.getString("mdts.logo.wirefinish", "engraved"), WIRE_FINISHES, "engraved");
        presetId = Core.settings.getString("mdts.logo.preset", "amber");
        recipeId = sanitize(Core.settings.getString("mdts.logo.recipe", "mono"), RECIPE_IDS, "mono");
        glassAlpha = Mathf.clamp(Core.settings.getFloat("mdts.logo.glassalpha", 0.46f), 0.20f, 0.80f);
        mainColorRgb = Core.settings.getInt("mdts.logo.mainrgb", 0xffd37f) & 0xffffff;
        faceRgb = Core.settings.getInt("mdts.logo.facergb", 0xffd37f) & 0xffffff;
        extrudeRgb = Core.settings.getInt("mdts.logo.extrudergb", 0xcc8257) & 0xffffff;
        wireRgb = Core.settings.getInt("mdts.logo.wirergb", 0xe0ab56) & 0xffffff;
        initialized = true;
        dirty = true;
    }

    public static void saveSettings(){
        if(Core.settings == null) return;
        Core.settings.put("mdts.logo.iconplanar", iconPlanar);
        Core.settings.put("mdts.logo.livewinicon", liveWindowIcon);
        Core.settings.put("mdts.logo.material", materialId);
        Core.settings.put("mdts.logo.wiremode", wireMode);
        Core.settings.put("mdts.logo.wirefinish", wireFinish);
        Core.settings.put("mdts.logo.preset", presetId);
        Core.settings.put("mdts.logo.recipe", recipeId);
        Core.settings.put("mdts.logo.glassalpha", glassAlpha);
        Core.settings.put("mdts.logo.mainrgb", mainColorRgb & 0xffffff);
        Core.settings.put("mdts.logo.facergb", faceRgb & 0xffffff);
        Core.settings.put("mdts.logo.extrudergb", extrudeRgb & 0xffffff);
        Core.settings.put("mdts.logo.wirergb", wireRgb & 0xffffff);
    }

    public static void resetDefaults(){
        iconPlanar = true;
        liveWindowIcon = true;
        materialId = MATERIAL_ROLLING;
        wireMode = "mt3";
        wireFinish = "engraved";
        recipeId = "mono";
        glassAlpha = 0.46f;
        rollIndex = 0;
        rollTimer = 0f;
        rollTransitioning = false;
        applyPreset(PRESETS[0]);
    }

    public static void applyPreset(Preset p){
        presetId = p.id;
        mainColorRgb = p.face;
        faceRgb = p.face;
        extrudeRgb = p.extrude;
        wireRgb = p.wire;
        markChanged();
    }

    public static void generateFromMain(int rgb, String recipe){
        mainColorRgb = rgb & 0xffffff;
        recipeId = sanitize(recipe, RECIPE_IDS, "mono");
        presetId = "custom";
        Palette gen = computeGeneratedPalette(mainColorRgb, recipeId);
        faceRgb = gen.face;
        extrudeRgb = gen.extrude;
        wireRgb = gen.wire;
        markChanged();
    }

    public static void markChanged(){
        dirty = true;
        saveSettings();
    }

    public static boolean isRolling(){
        return MATERIAL_ROLLING.equals(materialId);
    }

    /** Returns the steady material used for the Taskbar Icon (Machined Alloy when Rolling). */
    public static String effectiveIconMaterial(){
        return isRolling() ? ROLLING_ICON_MATERIAL : materialId;
    }

    private static String loc(String key, String fallback){
        return Core.bundle != null ? Core.bundle.get(key, fallback) : fallback;
    }

    public static String localizedMaterialName(String id, String fallback){
        return loc("iconstudio.mat." + id, fallback);
    }

    public static String localizedPresetName(Preset pr){
        return loc("iconstudio.preset." + pr.id, pr.name);
    }

    public static String localizedRecipeName(String id, String fallback){
        return loc("iconstudio.recipe." + id, fallback);
    }

    public static String localizedWireModeName(String id, String fallback){
        return loc("iconstudio.wire." + id, fallback);
    }

    public static String localizedWireFinishName(String id, String fallback){
        return loc("iconstudio.finish." + id, fallback);
    }

    /** Returns the currently displayed material name on the title screen. */
    public static String currentDisplayedMaterialName(){
        if(isRolling()){
            int idx = rollTransitioning ? (rollIndex + 1) % RENDER_MATERIAL_NAMES.length : rollIndex;
            return localizedMaterialName(RENDER_MATERIAL_IDS[idx], RENDER_MATERIAL_NAMES[idx]);
        }
        for(int i = 0; i < RENDER_MATERIAL_IDS.length; i++){
            if(RENDER_MATERIAL_IDS[i].equals(materialId)) return localizedMaterialName(RENDER_MATERIAL_IDS[i], RENDER_MATERIAL_NAMES[i]);
        }
        return localizedMaterialName(RENDER_MATERIAL_IDS[0], RENDER_MATERIAL_NAMES[0]);
    }

    public static Palette currentPalette(){
        return new Palette(faceRgb, extrudeRgb, wireRgb, VANILLA_OUTLINE_RGB);
    }

    public static String exportConfigString(){
        return "lockup=inside"
            + " title=depth"
            + " icon=" + (iconPlanar ? "planar" : "depth")
            + " mat=" + materialId
            + " iconMat=" + effectiveIconMaterial()
            + " wires=" + wireMode
            + " finish=" + wireFinish
            + " glass=" + Math.round(glassAlpha * 100f) + "%"
            + " main=#" + hex6(mainColorRgb)
            + " recipe=" + recipeId
            + " face=#" + hex6(faceRgb)
            + " extrude=#" + hex6(extrudeRgb)
            + " wire=#" + hex6(wireRgb)
            + " outline=#444444";
    }

    /** Generates a harmonized palette from a single chosen main RGB color (24-bit 0xRRGGBB). */
    public static Palette computeGeneratedPalette(int mainRgb, String recipe){
        float[] hsl = rgbToHsl((mainRgb >> 16) & 0xff, (mainRgb >> 8) & 0xff, mainRgb & 0xff);
        float h = hsl[0], s = hsl[1], l = hsl[2];
        float shadowShift = (h >= 38f && h <= 78f) ? -14f : (h > 78f && h < 190f ? 10f : -8f);
        boolean darkFace = l < 0.34f;

        int face, extrude, wire;
        if("dichroic".equals(recipe)){
            face = mainRgb & 0xffffff;
            extrude = hslToRgb(h + shadowShift, Math.min(1f, s * 1.08f), Math.max(0.11f, l * 0.50f));
            wire = darkFace
                ? hslToRgb(h + 28f, Math.min(1f, s * 0.95f + 0.12f), Math.min(0.76f, l + 0.22f))
                : hslToRgb(h + 26f, Math.min(1f, s * 1.05f), Math.max(0.20f, l - 0.14f));
        }else if("comp".equals(recipe)){
            // Complementary: opposite-hue accent directly on the wires for clear distinction from Tone-on-Tone
            face = mainRgb & 0xffffff;
            extrude = hslToRgb(h + shadowShift, Math.min(1f, s * 1.05f), Math.max(0.10f, l * 0.52f));
            wire = hslToRgb(h + 180f, Math.min(0.92f, Math.max(0.45f, s * 0.90f + 0.10f)),
                darkFace ? 0.68f : Math.max(0.32f, Math.min(0.66f, 0.96f - l)));
        }else if("darkcore".equals(recipe)){
            face = hslToRgb(h, Math.min(0.42f, s * 0.52f), 0.19f);
            extrude = hslToRgb(h + shadowShift, Math.min(0.45f, s * 0.55f), 0.10f);
            wire = hslToRgb(h, Math.min(0.95f, s * 0.92f + 0.05f), Math.max(0.48f, Math.min(0.72f, l)));
        }else{
            face = mainRgb & 0xffffff;
            extrude = hslToRgb(h + shadowShift, Math.min(1f, s * 1.06f), Math.max(0.10f, l * 0.52f));
            wire = darkFace
                ? hslToRgb(h, Math.min(1f, s * 0.90f), Math.min(0.68f, l + 0.15f))
                : hslToRgb(h, Math.min(1f, s * 1.04f), Math.max(0.18f, l - 0.13f));
        }

        return new Palette(face, extrude, wire, VANILLA_OUTLINE_RGB);
    }

    /** Renders the live < MINDUSTRY S > title screen logo (called from MenuFragment each frame). */
    public static void drawTitleLogo(String versionText){
        if(!initialized) loadSettings();

        TextureRegion vanillaLogo = Core.atlas.find("logo");
        float screenW = Core.graphics.getWidth();
        float screenH = Core.graphics.getHeight() - Core.scene.marginTop;
        float baseScale = Scl.scl(1f) * vanillaLogo.scale;

        ensureGpuResources(vanillaLogo);
        if(titleSRegion == null || logoLeftRegion == null || logoRchevRegion == null){
            float logow = Math.min(vanillaLogo.width * baseScale, screenW - Scl.scl(20f));
            float logoh = logow * (float)vanillaLogo.height / vanillaLogo.width;
            float fx = (int)(screenW / 2f);
            float fy = computeLogoCenterY(screenH, logoh);
            Draw.color();
            Draw.rect(vanillaLogo, fx, fy, logow, logoh);
            drawVersionLine(versionText, fx, fy, logoh);
            return;
        }

        // Advance rolling diagonal light-sweep animation cleanly on the Main Menu
        if(isRolling() && templateS != null){
            updateRollingAnimation(Core.graphics.getDeltaTime());
        }

        // Seamless < MINDUSTRY S > lockup (Title locked to Depth 86x107, unified #444444 outline)
        float totalSrcW = LOGO_LEFT_W + S_DEPTH_W - 5f + LOGO_RCHEV_W - 6f;
        float desiredW = totalSrcW * baseScale;
        float logow = Math.min(desiredW, screenW - Scl.scl(20f));
        float pxScale = logow / totalSrcW;
        float logoh = LOGO_FULL_H * pxScale;

        float fx = (int)(screenW / 2f);
        float fy = computeLogoCenterY(screenH, logoh);
        float startX = fx - logow / 2f;

        float leftW = LOGO_LEFT_W * pxScale;
        float sW = S_DEPTH_W * pxScale;
        float rchevW = LOGO_RCHEV_W * pxScale;

        float xLeft = startX + leftW / 2f;
        float xS = startX + (LOGO_LEFT_W - 5f) * pxScale + sW / 2f;
        float xRchev = startX + (LOGO_LEFT_W - 5f + S_DEPTH_W - 6f) * pxScale + rchevW / 2f;

        Draw.color();
        Draw.rect(logoLeftRegion, xLeft, fy, leftW, logoh);
        Draw.rect(logoRchevRegion, xRchev, fy, rchevW, logoh);
        Draw.rect(titleSRegion, xS, fy, sW, logoh);

        drawVersionLine(versionText, fx, fy, logoh);
    }

    /**
     * Draws the live < MINDUSTRY S > lockup scaled cleanly to fit inside an arbitrary rectangle
     * (used by the Settings Logo Studio dialog's live title preview).
     */
    public static void drawTitleLogoInBox(float bx, float by, float bw, float bh){
        if(!initialized) loadSettings();
        TextureRegion vanillaLogo = Core.atlas.find("logo");
        ensureGpuResources(vanillaLogo);
        if(titleSRegion == null || logoLeftRegion == null || logoRchevRegion == null){
            if(vanillaLogo != null){
                float scale = Math.min(bw / vanillaLogo.width, bh / vanillaLogo.height);
                Draw.color();
                Draw.rect(vanillaLogo, bx + bw / 2f, by + bh / 2f, vanillaLogo.width * scale, vanillaLogo.height * scale);
            }
            return;
        }
        if(isRolling() && templateS != null){
            updateRollingAnimation(Core.graphics.getDeltaTime());
        }

        float totalSrcW = LOGO_LEFT_W + S_DEPTH_W - 5f + LOGO_RCHEV_W - 6f;
        float pxScale = Math.min(bw / totalSrcW, bh / LOGO_FULL_H);
        float logow = totalSrcW * pxScale;
        float logoh = LOGO_FULL_H * pxScale;
        float startX = bx + (bw - logow) / 2f;
        float cy = by + bh / 2f;

        float leftW = LOGO_LEFT_W * pxScale;
        float sW = S_DEPTH_W * pxScale;
        float rchevW = LOGO_RCHEV_W * pxScale;

        float xLeft = startX + leftW / 2f;
        float xS = startX + (LOGO_LEFT_W - 5f) * pxScale + sW / 2f;
        float xRchev = startX + (LOGO_LEFT_W - 5f + S_DEPTH_W - 6f) * pxScale + rchevW / 2f;

        Draw.color();
        Draw.rect(logoLeftRegion, xLeft, cy, leftW, logoh);
        Draw.rect(logoRchevRegion, xRchev, cy, rchevW, logoh);
        Draw.rect(titleSRegion, xS, cy, sW, logoh);
    }

    private static void updateRollingAnimation(float dt){
        float clampedDt = Mathf.clamp(dt, 0f, 0.1f);
        rollTimer += clampedDt;

        if(!rollTransitioning){
            if(rollTimer >= ROLL_HOLD_SEC){
                rollTimer = 0f;
                rollTransitioning = true;
                int nextIdx = (rollIndex + 1) % RENDER_MATERIAL_IDS.length;
                if(rollToPix != null) rollToPix.dispose();
                rollToPix = renderEmblemPixmap(
                    templateS, currentPalette(), RENDER_MATERIAL_IDS[nextIdx],
                    wireMode, wireFinish, glassAlpha, false, false
                );
            }
            return;
        }

        float progress = Mathf.clamp(rollTimer / ROLL_TRANSITION_SEC, 0f, 1f);
        if(rollFromPix != null && rollToPix != null){
            if(rollBlendPix == null || rollBlendPix.width != rollFromPix.width || rollBlendPix.height != rollFromPix.height){
                if(rollBlendPix != null) rollBlendPix.dispose();
                rollBlendPix = new Pixmap(rollFromPix.width, rollFromPix.height);
            }
            blendDiagonalLightSweep(rollFromPix, rollToPix, templateS, progress, rollBlendPix);
            uploadTitleTexture(rollBlendPix);
        }

        if(progress >= 1f){
            rollIndex = (rollIndex + 1) % RENDER_MATERIAL_IDS.length;
            rollTimer = 0f;
            rollTransitioning = false;
            if(rollFromPix != null) rollFromPix.dispose();
            rollFromPix = rollToPix;
            rollToPix = null;
            if(rollFromPix != null){
                uploadTitleTexture(rollFromPix);
            }
        }
    }

    /**
     * Smooth diagonal light-sweep wipe from `from` -> `to` over progress in [0, 1].
     * Keeps the unified #444444 outline untouched while sweeping a crisp luminous prism glint
     * diagonally top-left -> bottom-right across the interior of the "S".
     */
    public static void blendDiagonalLightSweep(Pixmap from, Pixmap to, Pixmap template, float progress, Pixmap out){
        float t = Mathf.clamp(progress, 0f, 1f);
        float ease = t * t * (3f - 2f * t);
        float sweep = lerp(-0.15f, 1.15f, ease);
        float band = 0.105f;
        int w = out.width, h = out.height;

        for(int y = 0; y < h; y++){
            for(int x = 0; x < w; x++){
                int tpl = template.get(x, y);
                int tplA = tpl & 0xff;
                if(tplA < 10){
                    out.set(x, y, 0);
                    continue;
                }
                int lum = (tpl >>> 24) & 0xff;
                if(lum <= 69){
                    // Keep unified #444444 outline rock-steady throughout the sweep!
                    out.set(x, y, to.get(x, y));
                    continue;
                }

                float diag = (x * 0.72f + y * 0.68f) / 134f;
                int cFrom = from.get(x, y);
                int cTo = to.get(x, y);

                if(diag <= sweep - band){
                    out.set(x, y, cTo);
                    continue;
                }
                if(diag >= sweep + band){
                    out.set(x, y, cFrom);
                    continue;
                }

                // Smooth transition frontier + luminous diagonal sweep glint
                float u = Mathf.clamp((sweep + band - diag) / (2f * band), 0f, 1f);
                float mix = u * u * (3f - 2f * u);
                float r = lerp((cFrom >>> 24) & 0xff, (cTo >>> 24) & 0xff, mix);
                float g = lerp((cFrom >>> 16) & 0xff, (cTo >>> 16) & 0xff, mix);
                float b = lerp((cFrom >>> 8)  & 0xff, (cTo >>> 8)  & 0xff, mix);
                float a = lerp(cFrom & 0xff,          cTo & 0xff,          mix);

                float dist = (diag - sweep) / 0.036f;
                float glint = (float)Math.exp(-dist * dist) * 0.52f;
                if(glint > 0.01f){
                    r = lerp(r, 255f, glint);
                    g = lerp(g, 255f, glint);
                    b = lerp(b, 255f, glint);
                    a = Math.min(255f, a + (255f - a) * glint * 0.75f);
                }

                int ri = Mathf.clamp(Math.round(r), 0, 255);
                int gi = Mathf.clamp(Math.round(g), 0, 255);
                int bi = Mathf.clamp(Math.round(b), 0, 255);
                int ai = Mathf.clamp(Math.round(a), 0, 255);
                out.set(x, y, (ri << 24) | (gi << 16) | (bi << 8) | ai);
            }
        }
    }

    private static void uploadTitleTexture(Pixmap pix){
        if(titleSTex != null && (titleSTex.width != pix.width || titleSTex.height != pix.height)){
            titleSTex.dispose();
            titleSTex = null;
        }
        if(titleSTex == null){
            titleSTex = new Texture(pix);
            titleSTex.setFilter(Texture.TextureFilter.linear);
        }else{
            titleSTex.draw(pix);
        }
        titleSRegion = new TextureRegion(titleSTex);
    }

    private static float computeLogoCenterY(float screenH, float logoh){
        float fy = (int)(screenH - 6f - logoh) + logoh / 2f - (Core.graphics.isPortrait() ? Scl.scl(30f) : 0f);
        if(Core.settings.getBool("macnotch")){
            fy -= Scl.scl(macNotchHeight);
        }
        return fy;
    }

    private static void drawVersionLine(String versionText, float fx, float fy, float logoh){
        float versionY = fy - logoh / 2f - Scl.scl(2f);
        Fonts.outline.setColor(Color.white);
        Fonts.outline.draw(versionText, fx, versionY, Align.center);

        String status = mindustry.entities.EffectSizeProber.menuStatusText();
        float alpha = mindustry.entities.EffectSizeProber.menuStatusAlpha();
        if(status != null && alpha > 0.01f){
            float statusY = versionY - Fonts.outline.getLineHeight() - Scl.scl(4f);
            Fonts.outline.setColor(1f, 0.827f, 0.498f, alpha * 0.92f);
            Fonts.outline.draw(status, fx, statusY, Align.center);
            Fonts.outline.setColor(Color.white);
        }
    }

    /** Ensures CPU templates and GPU textures are built and synced with current settings. */
    private static void ensureGpuResources(TextureRegion vanillaLogo){
        if(logoLeftRegion == null && vanillaLogo != null && vanillaLogo.texture != null){
            float uSpan = vanillaLogo.u2 - vanillaLogo.u;
            logoLeftRegion = new TextureRegion(vanillaLogo.texture);
            logoLeftRegion.set(vanillaLogo.u, vanillaLogo.v, vanillaLogo.u + uSpan * ((float)LOGO_LEFT_W / LOGO_FULL_W), vanillaLogo.v2);
            logoLeftRegion.width = LOGO_LEFT_W;
            logoLeftRegion.height = LOGO_FULL_H;

            logoRchevRegion = new TextureRegion(vanillaLogo.texture);
            logoRchevRegion.set(vanillaLogo.u + uSpan * ((float)LOGO_RCHEV_X / LOGO_FULL_W), vanillaLogo.v, vanillaLogo.u2, vanillaLogo.v2);
            logoRchevRegion.width = LOGO_RCHEV_W;
            logoRchevRegion.height = LOGO_FULL_H;
        }

        if(templateS == null){
            Fi f = Core.files.internal("sprites/mindustrys-s-template.png");
            if(f != null && f.exists()){
                templateS = new Pixmap(f);
            }
        }
        if(templateVanillaIcon == null){
            Fi f = Core.files.internal("icons/icon.png");
            if(f != null && f.exists()){
                templateVanillaIcon = new Pixmap(f);
                vanillaIconTex = new Texture(templateVanillaIcon);
                vanillaIconTex.setFilter(Texture.TextureFilter.linear);
                vanillaIconRegion = new TextureRegion(vanillaIconTex);
            }
        }

        if(!dirty || templateS == null) return;
        dirty = false;

        Palette p = currentPalette();
        if(isRolling()){
            rollTransitioning = false;
            rollTimer = 0f;
            if(rollFromPix != null) rollFromPix.dispose();
            if(rollToPix != null){ rollToPix.dispose(); rollToPix = null; }
            rollFromPix = renderEmblemPixmap(
                templateS, p, RENDER_MATERIAL_IDS[rollIndex],
                wireMode, wireFinish, glassAlpha, false, false
            );
            uploadTitleTexture(rollFromPix);
        }else{
            if(rollFromPix != null){ rollFromPix.dispose(); rollFromPix = null; }
            if(rollToPix != null){ rollToPix.dispose(); rollToPix = null; }
            rollTransitioning = false;
            Pixmap titlePix = renderEmblemPixmap(templateS, p, materialId, wireMode, wireFinish, glassAlpha, false, false);
            uploadTitleTexture(titlePix);
            titlePix.dispose();
        }

        // Build steady 256x256 standalone sculpted S taskbar icon (Machined Alloy while Rolling)
        {
            Pixmap iconSPix = renderEmblemPixmap(templateS, p, effectiveIconMaterial(), wireMode, wireFinish, glassAlpha, iconPlanar, false);
            Pixmap composed = composeStandaloneIconPixmap(256, iconSPix);
            iconSPix.dispose();

            if(iconPreviewTex == null){
                iconPreviewTex = new Texture(composed);
                iconPreviewTex.setFilter(Texture.TextureFilter.linear);
            }else{
                iconPreviewTex.draw(composed);
            }
            iconPreviewRegion = new TextureRegion(iconPreviewTex);

            if(platform != null){
                if(liveWindowIcon){
                    platform.setWindowIcon(composed);
                }else if(templateVanillaIcon != null){
                    platform.setWindowIcon(templateVanillaIcon);
                }
            }
            composed.dispose();
        }
    }

    /**
     * Renders a crisp 256x256 standalone MindustryS "S" taskbar icon directly on a transparent
     * canvas (zero background box) so the S fills ~92% of the taskbar slot cleanly in either
     * Planar or Depth form.
     */
    public static Pixmap composeStandaloneIconPixmap(int size, Pixmap sEmblem){
        Pixmap out = new Pixmap(size, size);
        int targetH = Math.round(size * 0.92f);
        int targetW = Math.round(targetH * ((float)sEmblem.width / sEmblem.height));
        if(targetW > Math.round(size * 0.92f)){
            targetW = Math.round(size * 0.92f);
            targetH = Math.round(targetW * ((float)sEmblem.height / sEmblem.width));
        }
        int dstX = (size - targetW) / 2;
        int dstY = (size - targetH) / 2;

        for(int dy = 0; dy < targetH; dy++){
            int py = dstY + dy;
            if(py < 0 || py >= size) continue;
            float sy = (dy + 0.5f) * sEmblem.height / targetH - 0.5f;
            for(int dx = 0; dx < targetW; dx++){
                int px = dstX + dx;
                if(px < 0 || px >= size) continue;
                float sx = (dx + 0.5f) * sEmblem.width / targetW - 0.5f;
                int rgba = sampleBilinear(sEmblem, sx, sy);
                if((rgba & 0xff) > 1){
                    out.set(px, py, rgba);
                }
            }
        }
        return out;
    }

    /**
     * Core pixel-exact renderer for the MindustryS "S" emblem.
     * Supports all 9 materials, 3 dot-free wire modes (3-Thread, 2-Thread, Clean),
     * 3 wire finishes (Engraved, Embossed, Flat), Depth (86x107) and Planar (86x96),
     * always preserving the unified vanilla #444444 outer outline.
     */
    public static Pixmap renderEmblemPixmap(
        Pixmap template,
        Palette p,
        String matId,
        String wMode,
        String wFinish,
        float gAlpha,
        boolean planar,
        boolean isTiny
    ){
        boolean isGlass = "glass".equals(matId) || "frosted".equals(matId);
        boolean isObsidian = "obsidian".equals(matId);
        int srcW = template.width;
        int srcH = template.height;

        int outW = planar ? S_PLANAR_W : srcW;
        int outH = planar ? S_PLANAR_H : srcH;
        int yShift = planar ? 2 : 0;

        int[] cOut = unpackRgb(p.outline);
        int[] cFace = unpackRgb(p.face);
        float faceLum = cFace[0] * 0.299f + cFace[1] * 0.587f + cFace[2] * 0.114f;
        int[] wireLightRgb = faceLum < 75f ? unpackRgb(p.wire) : cFace;

        // Lifted sculpted volcanic obsidian extrusion (harmonized slightly with wire color so 3D shade never sinks into black mud)
        int[] cExt = isObsidian
            ? new int[]{
                Math.round(lerp(48f, wireLightRgb[0], 0.14f)),
                Math.round(lerp(48f, wireLightRgb[1], 0.14f)),
                Math.round(lerp(66f, wireLightRgb[2], 0.14f))
            }
            : unpackRgb(p.extrude);

        byte[] rgba = new byte[outW * outH * 4];
        boolean[] faceMask = new boolean[outW * outH];

        if(!planar){
            for(int y = 0; y < outH; y++){
                for(int x = 0; x < outW; x++){
                    int raw = template.get(x, y);
                    int a = raw & 0xff;
                    if(a < 10) continue;
                    int lum = (raw >>> 24) & 0xff;
                    int r, g, b, outA = a;

                    if(lum <= 69){
                        // Unified solid vanilla #444444 outline for EVERY material!
                        r = cOut[0]; g = cOut[1]; b = cOut[2];
                    }else if(lum <= 155){
                        float t = (lum - 68f) / (154f - 68f);
                        if(isGlass){
                            r = Math.round(lerp(cOut[0], cExt[0], t));
                            g = Math.round(lerp(cOut[1], cExt[1], t));
                            b = Math.round(lerp(cOut[2], cExt[2], t));
                            float wallA = lerp(1.0f, Math.min(0.80f, gAlpha + 0.24f), (float)Math.pow(t, 0.7));
                            outA = Math.round((a / 255f) * wallA * 255f);
                        }else{
                            float extShade = "flat".equals(matId) ? 1f : (0.90f + 0.16f * (1f - (float)x / outW));
                            r = Math.round(lerp(cOut[0], cExt[0] * extShade, t));
                            g = Math.round(lerp(cOut[1], cExt[1] * extShade, t));
                            b = Math.round(lerp(cOut[2], cExt[2] * extShade, t));
                        }
                    }else{
                        float t = (lum - 154f) / (255f - 154f);
                        r = Math.round(lerp(cExt[0], cFace[0], t));
                        g = Math.round(lerp(cExt[1], cFace[1], t));
                        b = Math.round(lerp(cExt[2], cFace[2], t));
                        if(lum >= 242){
                            faceMask[y * outW + x] = true;
                        }else if(isGlass){
                            outA = Math.round((a / 255f) * Math.min(0.82f, gAlpha + 0.26f) * 255f);
                        }
                    }
                    putPixel(rgba, (y * outW + x) * 4, r, g, b, outA);
                }
            }
        }else{
            float[] faceAlpha = new float[outW * outH];
            for(int sy = 0; sy < srcH; sy++){
                int dy = sy + yShift;
                if(dy < 0 || dy >= outH) continue;
                for(int sx = 0; sx < srcW; sx++){
                    int raw = template.get(sx, sy);
                    if((raw & 0xff) < 20) continue;
                    int lum = (raw >>> 24) & 0xff;
                    if(lum > 180){
                        float t = Math.min(1f, (lum - 180f) / (255f - 180f));
                        int di = dy * outW + sx;
                        faceAlpha[di] = t;
                        if(lum >= 242) faceMask[di] = true;
                    }
                }
            }

            float rMax = 4.0f;
            int rCeil = 4;
            for(int y = 0; y < outH; y++){
                for(int x = 0; x < outW; x++){
                    int di = y * outW + x;
                    float fa = faceAlpha[di];
                    int idx = di * 4;
                    if(fa >= 0.99f){
                        putPixel(rgba, idx, cFace[0], cFace[1], cFace[2], 255);
                        continue;
                    }
                    float minD = rMax + 2f;
                    int y0 = Math.max(0, y - rCeil), y1 = Math.min(outH - 1, y + rCeil);
                    int x0 = Math.max(0, x - rCeil), x1 = Math.min(outW - 1, x + rCeil);
                    for(int ny = y0; ny <= y1; ny++){
                        int ddy = ny - y;
                        for(int nx = x0; nx <= x1; nx++){
                            if(faceAlpha[ny * outW + nx] > 0.5f){
                                int ddx = nx - x;
                                float d = (float)Math.hypot(ddx, ddy);
                                if(d < minD) minD = d;
                            }
                        }
                    }
                    if(fa > 0.01f){
                        putPixel(rgba, idx,
                            Math.round(lerp(cOut[0], cFace[0], fa)),
                            Math.round(lerp(cOut[1], cFace[1], fa)),
                            Math.round(lerp(cOut[2], cFace[2], fa)),
                            255);
                    }else if(minD <= rMax + 0.5f){
                        float oa = minD <= rMax - 0.5f ? 1f : Math.max(0f, rMax + 0.5f - minD);
                        putPixel(rgba, idx, cOut[0], cOut[1], cOut[2], Math.round(oa * 255f));
                    }
                }
            }
        }

        applyMaterialToFace(rgba, faceMask, outW, outH, matId, yShift, isTiny, gAlpha, wireLightRgb);

        byte[] wireOverlay = new byte[outW * outH * 4];
        rasterizeWires(wireOverlay, outW, outH, p, wMode, isTiny, yShift);

        compositeWires(rgba, wireOverlay, faceMask, outW, outH, wFinish, isTiny, isGlass, matId, yShift, wireLightRgb);

        if(isGlass){
            applyGlassSurfaceGlaze(rgba, faceMask, outW, outH, matId, yShift, isTiny);
        }

        Pixmap pix = new Pixmap(outW, outH);
        for(int y = 0; y < outH; y++){
            for(int x = 0; x < outW; x++){
                int idx = (y * outW + x) * 4;
                int r = rgba[idx] & 0xff;
                int g = rgba[idx + 1] & 0xff;
                int b = rgba[idx + 2] & 0xff;
                int a = rgba[idx + 3] & 0xff;
                pix.set(x, y, (r << 24) | (g << 16) | (b << 8) | a);
            }
        }
        return pix;
    }

    private static void applyMaterialToFace(byte[] dst, boolean[] faceMask, int w, int h, String matId, int yShift, boolean isTiny, float gAlpha, int[] wireLightRgb){
        if("flat".equals(matId)) return;
        boolean isGlass = "glass".equals(matId) || "frosted".equals(matId);
        boolean isObsidian = "obsidian".equals(matId);

        for(int y = 0; y < h; y++){
            int sy = y - yShift;
            for(int x = 0; x < w; x++){
                int i = y * w + x;
                if(!faceMask[i]) continue;
                int idx = i * 4;
                float r = dst[idx] & 0xff;
                float g = dst[idx + 1] & 0xff;
                float b = dst[idx + 2] & 0xff;

                boolean up = y > 0 && !faceMask[(y - 1) * w + x];
                boolean lt = x > 0 && !faceMask[y * w + (x - 1)];
                boolean dn = y < h - 1 && !faceMask[(y + 1) * w + x];
                boolean rt = x < w - 1 && !faceMask[y * w + (x + 1)];
                boolean anyEdge1 = up || lt || dn || rt;

                boolean tl1 = up || lt;
                boolean tl2 = !tl1 && ((y > 1 && !faceMask[(y - 2) * w + x]) || (x > 1 && !faceMask[y * w + (x - 2)]));
                boolean br1 = dn || rt;
                boolean br2 = !br1 && ((y < h - 2 && !faceMask[(y + 2) * w + x]) || (x < w - 2 && !faceMask[y * w + (x + 2)]));
                boolean anyEdge2 = !anyEdge1 && (tl2 || br2);

                float diag = (x * 0.72f + sy * 0.68f) / 115f;
                float vGrad = (sy - 46f) / 42f;

                if(isObsidian){
                    // Lifted luminous volcanic obsidian: smoky indigo-slate base tinted subtly by wire color,
                    // bold glossy diagonal light sweeps, and crisp top-left glass bevel catch-light!
                    float sheen1 = (float)Math.exp(-Math.pow((diag - 0.35f) / 0.135f, 2));
                    float sheen2 = (float)Math.exp(-Math.pow((diag - 0.77f) / 0.115f, 2)) * 0.62f;
                    float lightBeam = Math.min(1f, sheen1 + sheen2);
                    float microFacet = (!isTiny && (posMod(x * 0.65f - sy * 0.75f + 80f, 28f) < 14f)) ? 9f : 0f;

                    float baseR = lerp(36f, wireLightRgb[0], 0.12f);
                    float baseG = lerp(36f, wireLightRgb[1], 0.12f);
                    float baseB = lerp(52f, wireLightRgb[2], 0.12f);

                    float or = baseR + lightBeam * 70f + microFacet - vGrad * 6f;
                    float og = baseG + lightBeam * 74f + microFacet - vGrad * 6f;
                    float ob = baseB + lightBeam * 88f + microFacet - vGrad * 6f;
                    if(tl1){ or += 68f; og += 72f; ob += 86f; }
                    else if(tl2 && !isTiny){ or += 24f; og += 26f; ob += 34f; }
                    else if(br1){ or *= 0.72f; og *= 0.72f; ob *= 0.76f; }
                    putPixel(dst, idx, Math.round(or), Math.round(og), Math.round(ob), 255);
                    continue;
                }

                if(isGlass){
                    if("glass".equals(matId)){
                        float a = gAlpha;
                        r = lerp(r, 255f, 0.08f);
                        g = lerp(g, 255f, 0.08f);
                        b = lerp(b, 255f, 0.08f);
                        if(anyEdge1){
                            float rimWhite = tl1 ? 0.68f : 0.42f;
                            r = lerp(r, 255f, rimWhite);
                            g = lerp(g, 255f, rimWhite);
                            b = lerp(b, 255f, rimWhite);
                            a = Math.min(0.95f, gAlpha + (tl1 ? 0.44f : 0.30f));
                        }else if(anyEdge2 && !isTiny){
                            a = Math.min(0.86f, gAlpha + 0.16f);
                            if(tl2){
                                r = lerp(r, 255f, 0.22f);
                                g = lerp(g, 255f, 0.22f);
                                b = lerp(b, 255f, 0.22f);
                            }
                        }
                        putPixel(dst, idx, Math.round(r), Math.round(g), Math.round(b), Math.round(Mathf.clamp(a) * 255f));
                    }else{
                        float hash = (float)(Math.sin(x * 12.9898 + y * 78.233) * 43758.5453);
                        float frac = hash - (float)Math.floor(hash);
                        float grain = isTiny ? 0f : (frac - 0.5f) * 0.09f;
                        float a = Math.min(0.86f, gAlpha + 0.16f + grain * 0.4f);
                        float milk = 0.24f + Math.max(0f, grain);
                        r = lerp(r, 245f, milk);
                        g = lerp(g, 250f, milk);
                        b = lerp(b, 255f, milk);
                        if(anyEdge1){
                            float rimWhite = tl1 ? 0.58f : 0.34f;
                            r = lerp(r, 255f, rimWhite);
                            g = lerp(g, 255f, rimWhite);
                            b = lerp(b, 255f, rimWhite);
                            a = Math.min(0.94f, a + (tl1 ? 0.28f : 0.18f));
                        }
                        putPixel(dst, idx, Math.round(r), Math.round(g), Math.round(b), Math.round(Mathf.clamp(a) * 255f));
                    }
                    continue;
                }

                float lift = 0f;
                if("machined".equals(matId)){
                    lift += -vGrad * 0.08f;
                    lift += (float)Math.exp(-Math.pow((diag - 0.36f) / 0.095f, 2)) * 0.24f;
                    lift += (float)Math.exp(-Math.pow((diag - 0.70f) / 0.055f, 2)) * 0.11f;
                    if(!isTiny){
                        if(tl1) lift += 0.34f;
                        else if(tl2) lift += 0.14f;
                        else if(br1) lift -= 0.26f;
                        else if(br2) lift -= 0.11f;
                    }else{
                        if(tl1) lift += 0.36f;
                        else if(br1) lift -= 0.26f;
                    }
                }else if("brushed".equals(matId)){
                    float grain = (float)(Math.sin(y * 2.1) * 0.5 + Math.sin(y * 5.3 + x * 0.15) * 0.5) * (isTiny ? 0.02f : 0.055f);
                    float sweep = (float)Math.exp(-Math.pow((diag - 0.32f) / 0.13f, 2)) * 0.30f
                        - (float)Math.exp(-Math.pow((diag - 0.62f) / 0.14f, 2)) * 0.12f
                        + (float)Math.exp(-Math.pow((diag - 0.86f) / 0.10f, 2)) * 0.16f;
                    lift += sweep + grain - vGrad * 0.05f;
                    if(tl1) lift += 0.30f;
                    else if(tl2 && !isTiny) lift += 0.10f;
                    else if(br1) lift -= 0.24f;
                }else if("pcb".equals(matId)){
                    float weave = (!isTiny && ((x % 3 == 0) != (y % 3 == 0))) ? -0.045f : 0.015f;
                    lift += weave - vGrad * 0.09f;
                    if(tl1) lift += 0.22f;
                    else if(br1) lift -= 0.24f;
                    else if(br2 && !isTiny) lift -= 0.10f;
                }else if("crystal".equals(matId)){
                    float f1 = posMod(x + sy * 0.9f, 34f) < 17f ? 0.08f : -0.06f;
                    float f2 = (x * 0.85f - sy) > -18f ? 0.09f : -0.08f;
                    float f3 = (x + sy * 1.35f) < 76f ? 0.11f : -0.05f;
                    float glint = (!isTiny && Math.abs((x + sy) - 52f) < 2.2f) ? 0.24f : 0f;
                    lift += f1 + f2 + f3 + glint;
                    if(tl1) lift += 0.38f;
                    else if(br1) lift -= 0.26f;
                }else if("carbon".equals(matId)){
                    int tw = (x + y) & 3;
                    float weave = isTiny ? 0f : (tw == 0 ? 0.09f : tw == 1 ? 0.03f : tw == 2 ? -0.07f : -0.03f);
                    float sheen = (float)Math.exp(-Math.pow((diag - 0.42f) / 0.18f, 2)) * 0.13f;
                    lift += weave + sheen - vGrad * 0.06f;
                    if(tl1) lift += 0.28f;
                    else if(tl2 && !isTiny) lift += 0.10f;
                    else if(br1) lift -= 0.28f;
                }

                if(lift > 0f){
                    float t = Math.min(0.68f, lift);
                    r = lerp(r, 255f, t * 0.82f);
                    g = lerp(g, 255f, t * 0.84f);
                    b = lerp(b, 255f, t * 0.86f);
                }else if(lift < 0f){
                    float t = Math.min(0.62f, -lift);
                    r *= (1f - t);
                    g *= (1f - t);
                    b *= (1f - t);
                }
                putPixel(dst, idx, Math.round(r), Math.round(g), Math.round(b), dst[idx + 3] & 0xff);
            }
        }
    }

    private static void rasterizeWires(byte[] ov, int w, int h, Palette p, String mode, boolean isTiny, int yShift){
        int[] cWire = unpackRgb(p.wire);

        if("mt3".equals(mode)){
            float lw = isTiny ? 1.6f : 1.3f;
            strokeParallelSpine(ov, w, h, -3.5f, yShift, lw, cWire);
            strokeParallelSpine(ov, w, h,  0.0f, yShift, lw, cWire);
            strokeParallelSpine(ov, w, h,  3.5f, yShift, lw, cWire);
        }else if("mt2".equals(mode)){
            float lw = isTiny ? 2.0f : 1.5f;
            strokeParallelSpine(ov, w, h, -2.3f, yShift, lw, cWire);
            strokeParallelSpine(ov, w, h,  2.3f, yShift, lw, cWire);
        }else{
            float lw = isTiny ? 2.5f : 2.2f;
            strokeParallelSpine(ov, w, h, 0.0f, yShift, lw, cWire);
        }
    }

    private static void strokeParallelSpine(byte[] ov, int w, int h, float d, int yShift, float lineWidth, int[] rgb){
        float kd = K45 * d;
        float[] px = {
            72f, 19f + kd, 15.5f + d, 15.5f + d, 19f + kd,
            66.5f + kd, 70f + d, 70f + d, 66.5f + kd, 13f
        };
        float[] py = {
            14.5f + d + yShift, 14.5f + d + yShift, 18f + kd + yShift,
            44.5f - kd + yShift, 48f - d + yShift, 48f - d + yShift,
            51.5f - kd + yShift, 74f + kd + yShift, 77.5f + d + yShift,
            77.5f + d + yShift
        };

        float halfW = lineWidth * 0.5f;
        int pad = (int)Math.ceil(halfW + 1.5f);
        for(int y = 0; y < h; y++){
            float fy = y + 0.5f;
            for(int x = 0; x < w; x++){
                float fx = x + 0.5f;
                float minDist = 1e6f;
                for(int s = 0; s < px.length - 1; s++){
                    float x0 = px[s], y0 = py[s], x1 = px[s + 1], y1 = py[s + 1];
                    if(fx < Math.min(x0, x1) - pad || fx > Math.max(x0, x1) + pad
                        || fy < Math.min(y0, y1) - pad || fy > Math.max(y0, y1) + pad){
                        continue;
                    }
                    float dist = distToSegment(fx, fy, x0, y0, x1, y1);
                    if(dist < minDist) minDist = dist;
                }
                float alpha = Mathf.clamp(halfW + 0.5f - minDist, 0f, 1f);
                if(alpha > 0.01f){
                    blendOverlay(ov, (y * w + x) * 4, rgb[0], rgb[1], rgb[2], alpha);
                }
            }
        }
    }

    private static void compositeWires(
        byte[] cur, byte[] od, boolean[] faceMask, int w, int h,
        String finish, boolean isTiny, boolean isGlass, String matId, int yShift, int[] wireLightRgb
    ){
        boolean isObsidian = "obsidian".equals(matId);
        for(int y = 0; y < h; y++){
            int sy = y - yShift;
            for(int x = 0; x < w; x++){
                int i = y * w + x;
                if(!faceMask[i]) continue;
                int idx = i * 4;
                float oa = (od[idx + 3] & 0xff) / 255f;

                if(isObsidian){
                    float diag = (x * 0.72f + sy * 0.68f) / 115f;
                    float beam1 = (float)Math.exp(-Math.pow((diag - 0.35f) / 0.155f, 2));
                    float beam2 = (float)Math.exp(-Math.pow((diag - 0.77f) / 0.14f, 2)) * 0.78f;
                    // Raised shadow floor (0.48) so wires stay cleanly legible end-to-end while flaring brightly in light!
                    float lightAmt = Math.min(1f, 0.48f + 0.68f * Math.max(beam1, beam2));

                    if(!isTiny && oa <= 0.15f){
                        int n1 = x > 0 ? (od[(y * w + (x - 1)) * 4 + 3] & 0xff) : 0;
                        int n2 = x < w - 1 ? (od[(y * w + (x + 1)) * 4 + 3] & 0xff) : 0;
                        int n3 = y > 0 ? (od[((y - 1) * w + x) * 4 + 3] & 0xff) : 0;
                        int n4 = y < h - 1 ? (od[((y + 1) * w + x) * 4 + 3] & 0xff) : 0;
                        float glow1 = Math.max(Math.max(n1, n2), Math.max(n3, n4)) / 255f;
                        int d1 = (x > 1) ? (od[(y * w + (x - 2)) * 4 + 3] & 0xff) : 0;
                        int d2 = (x < w - 2) ? (od[(y * w + (x + 2)) * 4 + 3] & 0xff) : 0;
                        int d3 = (y > 1) ? (od[((y - 2) * w + x) * 4 + 3] & 0xff) : 0;
                        int d4 = (y < h - 2) ? (od[((y + 2) * w + x) * 4 + 3] & 0xff) : 0;
                        float glow2 = Math.max(Math.max(d1, d2), Math.max(d3, d4)) / 255f;
                        float gt = Math.max(glow1 * 0.40f, glow2 * 0.16f) * lightAmt;
                        if(gt > 0.03f){
                            putPixel(cur, idx,
                                Math.round(lerp(cur[idx] & 0xff, wireLightRgb[0], gt)),
                                Math.round(lerp(cur[idx + 1] & 0xff, wireLightRgb[1], gt)),
                                Math.round(lerp(cur[idx + 2] & 0xff, wireLightRgb[2], gt)),
                                cur[idx + 3] & 0xff);
                        }
                        continue;
                    }
                    if(oa <= 0.01f) continue;
                    float hotCore = Math.max(0f, (lightAmt - 0.65f) / 0.35f) * 0.48f;
                    float lr = lerp(wireLightRgb[0] * lightAmt, 255f, hotCore);
                    float lg = lerp(wireLightRgb[1] * lightAmt, 255f, hotCore);
                    float lb = lerp(wireLightRgb[2] * lightAmt, 255f, hotCore);
                    float blend = oa * (0.55f + 0.45f * lightAmt);
                    putPixel(cur, idx,
                        Math.round(lerp(cur[idx] & 0xff, lr, blend)),
                        Math.round(lerp(cur[idx + 1] & 0xff, lg, blend)),
                        Math.round(lerp(cur[idx + 2] & 0xff, lb, blend)),
                        cur[idx + 3] & 0xff);
                    continue;
                }

                if(!isTiny && !"flat".equals(finish) && oa <= 0.15f){
                    float upLeftA = (x > 0 && y > 0) ? (od[((y - 1) * w + (x - 1)) * 4 + 3] & 0xff) / 255f : 0f;
                    float downRightA = (x < w - 1 && y < h - 1) ? (od[((y + 1) * w + (x + 1)) * 4 + 3] & 0xff) / 255f : 0f;
                    if("engraved".equals(finish)){
                        if(upLeftA > 0.35f){
                            float t = (isGlass ? 0.34f : 0.24f) * upLeftA;
                            int outA = isGlass ? Math.min(240, Math.round((cur[idx + 3] & 0xff) + 38f * upLeftA)) : (cur[idx + 3] & 0xff);
                            putPixel(cur, idx,
                                Math.round(lerp(cur[idx] & 0xff, 255f, t)),
                                Math.round(lerp(cur[idx + 1] & 0xff, 255f, t)),
                                Math.round(lerp(cur[idx + 2] & 0xff, 255f, t)),
                                outA);
                        }
                    }else if("embossed".equals(finish)){
                        if(upLeftA > 0.35f){
                            float t = 1f - 0.30f * upLeftA;
                            putPixel(cur, idx,
                                Math.round((cur[idx] & 0xff) * t),
                                Math.round((cur[idx + 1] & 0xff) * t),
                                Math.round((cur[idx + 2] & 0xff) * t),
                                cur[idx + 3] & 0xff);
                        }else if(downRightA > 0.35f){
                            float t = 0.26f * downRightA;
                            putPixel(cur, idx,
                                Math.round(lerp(cur[idx] & 0xff, 255f, t)),
                                Math.round(lerp(cur[idx + 1] & 0xff, 255f, t)),
                                Math.round(lerp(cur[idx + 2] & 0xff, 255f, t)),
                                cur[idx + 3] & 0xff);
                        }
                    }
                    continue;
                }

                if(oa <= 0.01f) continue;
                float wr = od[idx] & 0xff;
                float wg = od[idx + 1] & 0xff;
                float wb = od[idx + 2] & 0xff;
                if(isGlass){
                    float wireAlpha = oa * ("embossed".equals(finish) ? 0.76f : 0.62f);
                    float curA = (cur[idx + 3] & 0xff) / 255f;
                    float outA = Math.min(0.95f, wireAlpha + curA * (1f - wireAlpha));
                    if("embossed".equals(finish)){
                        wr = lerp(wr, 255f, 0.25f); wg = lerp(wg, 255f, 0.25f); wb = lerp(wb, 255f, 0.25f);
                    }
                    float mix = wireAlpha / Math.max(0.05f, outA);
                    putPixel(cur, idx,
                        Math.round(lerp(cur[idx] & 0xff, wr, mix)),
                        Math.round(lerp(cur[idx + 1] & 0xff, wg, mix)),
                        Math.round(lerp(cur[idx + 2] & 0xff, wb, mix)),
                        Math.round(outA * 255f));
                }else{
                    if("engraved".equals(finish)){
                        wr *= 0.86f; wg *= 0.86f; wb *= 0.88f;
                    }else if("embossed".equals(finish)){
                        wr = lerp(wr, 255f, 0.14f); wg = lerp(wg, 255f, 0.14f); wb = lerp(wb, 255f, 0.14f);
                    }
                    putPixel(cur, idx,
                        Math.round(lerp(cur[idx] & 0xff, wr, oa)),
                        Math.round(lerp(cur[idx + 1] & 0xff, wg, oa)),
                        Math.round(lerp(cur[idx + 2] & 0xff, wb, oa)),
                        cur[idx + 3] & 0xff);
                }
            }
        }
    }

    private static void applyGlassSurfaceGlaze(byte[] dst, boolean[] faceMask, int w, int h, String matId, int yShift, boolean isTiny){
        for(int y = 0; y < h; y++){
            int sy = y - yShift;
            for(int x = 0; x < w; x++){
                int i = y * w + x;
                if(!faceMask[i]) continue;
                int idx = i * 4;
                float diag = (x * 0.68f + sy * 0.73f) / 115f;
                float spec = 0f;
                if("glass".equals(matId)){
                    if(diag > 0.22f && diag < 0.30f){
                        float edge = Math.min(Math.min((diag - 0.22f) / 0.015f, (0.30f - diag) / 0.015f), 1f);
                        spec += 0.42f * edge;
                    }
                    if(!isTiny && diag > 0.33f && diag < 0.355f){
                        spec += 0.24f;
                    }
                }else{
                    spec = (float)Math.exp(-Math.pow((diag - 0.30f) / 0.15f, 2)) * 0.16f;
                }
                if(spec > 0.005f){
                    float curA = (dst[idx + 3] & 0xff) / 255f;
                    float outA = Math.min(0.96f, curA + spec * (1f - curA) * 0.85f);
                    float blend = Math.min(0.85f, spec / Math.max(0.15f, outA));
                    putPixel(dst, idx,
                        Math.round(lerp(dst[idx] & 0xff, 255f, blend)),
                        Math.round(lerp(dst[idx + 1] & 0xff, 255f, blend)),
                        Math.round(lerp(dst[idx + 2] & 0xff, 255f, blend)),
                        Math.round(outA * 255f));
                }
            }
        }
    }

    // =========================================================================
    // INLINE SETTINGS CATEGORY: ICON STUDIO (WITH LIVE TITLE & TASKBAR PREVIEW)
    // =========================================================================

    /** Builds the Icon Studio directly inline inside the Settings -> Icon Studio category page. */
    public static void buildInlineStudio(Table parent){
        if(!initialized) loadSettings();

        parent.table(body -> {
            body.top().left().defaults().left().growX().padBottom(8f);

            // 1. LIVE TITLE LOGO PREVIEW BANNER
            body.table(Styles.black6, prev -> {
                prev.margin(14f, 18f, 12f, 18f);
                prev.add(new arc.scene.Element(){
                    @Override
                    public void draw(){
                        drawTitleLogoInBox(x, y, width, height);
                    }
                }).width(620f).height(88f).row();

                prev.table(bar -> {
                    bar.left();
                    Label subLbl = bar.add("").color(Color.lightGray).fontScale(0.84f).left().growX().get();
                    subLbl.update(() -> subLbl.setText(
                        isRolling()
                            ? Core.bundle.format("iconstudio.preview.rolling", currentDisplayedMaterialName())
                            : Core.bundle.format("iconstudio.preview.static", currentDisplayedMaterialName())
                    ));
                    TextButton copyBtn = bar.button("@iconstudio.copy", Icon.copy, Styles.flatt, () -> {
                        Core.app.setClipboardText(exportConfigString());
                        if(ui != null && ui.hudfrag != null){
                            ui.showInfoFade("@iconstudio.copied");
                        }
                    }).size(164f, 36f).padRight(6f).get();
                    copyBtn.getLabel().setWrap(false);

                    TextButton resetBtn = bar.button("@iconstudio.reset", Icon.refresh, Styles.flatt, MindustrySBranding::resetDefaults)
                        .size(112f, 36f).get();
                    resetBtn.getLabel().setWrap(false);
                }).growX().padTop(8f);
            }).growX().padBottom(10f).row();

            // 2. Surface Material (Rolling default + all 9 materials)
            body.table(mHdr -> {
                mHdr.left();
                mHdr.add("@iconstudio.material").color(Pal.accent).fontScale(0.96f).padRight(8f);
                Label liveLbl = mHdr.add("").color(Color.lightGray).fontScale(0.84f).left().get();
                liveLbl.update(() -> liveLbl.setText(isRolling() ? Core.bundle.format("iconstudio.material.now", currentDisplayedMaterialName()) : ""));
            }).padTop(2f).padBottom(2f).row();

            body.table(grid -> {
                grid.left().defaults().height(38f).width(214f).pad(2f);
                for(int i = 0; i < MATERIAL_IDS.length; i++){
                    final String mId = MATERIAL_IDS[i];
                    addToggleBtn(grid, localizedMaterialName(mId, MATERIAL_NAMES[i]), () -> mId.equals(materialId), () -> {
                        materialId = mId;
                        markChanged();
                    });
                    if(i % 3 == 2) grid.row();
                }
            }).row();

            // Live glass opacity slider (shown when Rolling, Colored Glass, or Frosted Glass is active)
            body.table(gRow -> {
                gRow.left();
                gRow.visible(() -> isRolling() || "glass".equals(materialId) || "frosted".equals(materialId));
                gRow.add("@iconstudio.glassopacity").color(Color.lightGray).padRight(10f);
                Label pctLbl = new Label("");
                pctLbl.update(() -> pctLbl.setText(Math.round(glassAlpha * 100f) + "%"));
                Slider sl = new Slider(20f, 80f, 1f, false);
                sl.setValue(glassAlpha * 100f);
                sl.moved(v -> {
                    glassAlpha = v / 100f;
                    markChanged();
                });
                gRow.add(sl).width(280f).padRight(10f);
                gRow.add(pctLbl).width(56f);
            }).row();

            // 3. Color Presets (all 10)
            addSectionTitle(body, "@iconstudio.presets");
            body.table(pGrid -> {
                pGrid.left().defaults().height(38f).width(322f).pad(2f);
                for(int i = 0; i < PRESETS.length; i++){
                    final Preset pr = PRESETS[i];
                    TextButton btn = pGrid.button("", Styles.flatTogglet, () -> applyPreset(pr)).get();
                    btn.clearChildren();
                    btn.left().margin(0f, 10f, 0f, 10f);
                    btn.image().color(rgbColor(pr.face)).size(16f).padRight(8f);
                    Label lbl = btn.add(localizedPresetName(pr)).fontScale(0.92f).left().growX().get();
                    lbl.setWrap(false);
                    btn.update(() -> btn.setChecked(pr.id.equals(presetId)));
                    if(i % 2 == 1) pGrid.row();
                }
            }).row();

            // 4. Generate From One Main Color (4 recipes)
            addSectionTitle(body, "@iconstudio.generate");
            body.table(genRow -> {
                genRow.left().defaults().height(38f).pad(2f);
                TextButton pickBtn = genRow.button("", Styles.flatt, () -> {
                    ui.picker.show(rgbColor(mainColorRgb), false, col -> {
                        generateFromMain(colorToRgb(col), recipeId);
                    });
                }).width(196f).get();
                pickBtn.clearChildren();
                pickBtn.left().margin(0f, 10f, 0f, 10f);
                Image mainSwatch = pickBtn.image().size(16f).padRight(8f).get();
                mainSwatch.update(() -> mainSwatch.setColor(rgbColor(mainColorRgb)));
                Label pickLbl = pickBtn.add("@iconstudio.pickmain").fontScale(0.92f).left().get();
                pickLbl.setWrap(false);

                addToggleBtn(genRow, localizedRecipeName(RECIPE_IDS[0], RECIPE_NAMES[0]), () -> RECIPE_IDS[0].equals(recipeId), () -> generateFromMain(mainColorRgb, RECIPE_IDS[0])).width(220f);
                addToggleBtn(genRow, localizedRecipeName(RECIPE_IDS[1], RECIPE_NAMES[1]), () -> RECIPE_IDS[1].equals(recipeId), () -> generateFromMain(mainColorRgb, RECIPE_IDS[1])).width(220f);
                genRow.row();
                genRow.add();
                addToggleBtn(genRow, localizedRecipeName(RECIPE_IDS[2], RECIPE_NAMES[2]), () -> RECIPE_IDS[2].equals(recipeId), () -> generateFromMain(mainColorRgb, RECIPE_IDS[2])).width(220f);
                addToggleBtn(genRow, localizedRecipeName(RECIPE_IDS[3], RECIPE_NAMES[3]), () -> RECIPE_IDS[3].equals(recipeId), () -> generateFromMain(mainColorRgb, RECIPE_IDS[3])).width(220f);
            }).row();

            // 5. Wires & Finish (3 dot-free modes + 3 finishes)
            addSectionTitle(body, "@iconstudio.wires");
            body.table(wGrid -> {
                wGrid.left().defaults().height(36f).width(214f).pad(2f);
                for(int i = 0; i < WIRE_MODES.length; i++){
                    final String wm = WIRE_MODES[i];
                    addToggleBtn(wGrid, localizedWireModeName(wm, WIRE_MODE_NAMES[i]), () -> wm.equals(wireMode), () -> {
                        wireMode = wm;
                        markChanged();
                    });
                }
            }).row();

            body.table(fRow -> {
                fRow.left().defaults().height(36f).padRight(6f);
                fRow.add("@iconstudio.finish").color(Color.lightGray).padRight(8f);
                for(int i = 0; i < WIRE_FINISHES.length; i++){
                    final String wf = WIRE_FINISHES[i];
                    addToggleBtn(fRow, localizedWireFinishName(wf, WIRE_FINISH_NAMES[i]), () -> wf.equals(wireFinish), () -> {
                        wireFinish = wf;
                        markChanged();
                    }).width(164f);
                }
            }).row();

            // 6. Taskbar Icon (Standalone Sculpted S + Planar/Depth toggle + live taskbar sync + preview)
            addSectionTitle(body, "@iconstudio.taskbar");
            body.table(iconCtrl -> {
                iconCtrl.left().defaults().height(36f).padRight(6f);
                iconCtrl.add("@iconstudio.iconform").color(Color.lightGray).padRight(6f);
                addToggleBtn(iconCtrl, "@iconstudio.form.planar", () -> iconPlanar, () -> { iconPlanar = true; markChanged(); }).width(110f);
                addToggleBtn(iconCtrl, "@iconstudio.form.depth", () -> !iconPlanar, () -> { iconPlanar = false; markChanged(); }).width(110f);
                iconCtrl.check("@iconstudio.livewindowicon", liveWindowIcon, b -> {
                    liveWindowIcon = b;
                    markChanged();
                }).update(cb -> cb.setChecked(liveWindowIcon)).padLeft(14f);
            }).row();

            body.table(Styles.black5, iconRow -> {
                iconRow.margin(12f).left();
                iconRow.table(col -> {
                    col.add(new arc.scene.Element(){
                        @Override
                        public void draw(){
                            if(vanillaIconRegion != null){
                                Draw.color();
                                Draw.rect(vanillaIconRegion, x + width / 2f, y + height / 2f, width, height);
                            }
                        }
                    }).size(80f).row();
                    col.add("@iconstudio.icon.default").color(Color.lightGray).fontScale(0.84f).padTop(4f);
                }).padRight(28f);

                for(int sz : new int[]{80, 32, 16}){
                    iconRow.table(col -> {
                        col.add(new arc.scene.Element(){
                            @Override
                            public void draw(){
                                if(iconPreviewRegion != null){
                                    Draw.color();
                                    Draw.rect(iconPreviewRegion, x + width / 2f, y + height / 2f, width, height);
                                }
                            }
                        }).size(sz).row();
                        col.add(sz + "px").color(Color.lightGray).fontScale(0.84f).padTop(4f);
                    }).padRight(24f).bottom();
                }
            }).growX().row();
        }).width(660f).left().row();
    }

    private static void addSectionTitle(Table t, String title){
        t.add(title).color(Pal.accent).fontScale(0.95f).padTop(4f).padBottom(2f).left().row();
    }

    private static Cell<TextButton> addToggleBtn(Table t, String label, arc.func.Boolp checked, Runnable onClick){
        Cell<TextButton> cell = t.button(label, Styles.flatTogglet, onClick);
        TextButton btn = cell.get();
        btn.getLabel().setWrap(false);
        btn.getLabel().setFontScale(0.90f);
        btn.getLabelCell().pad(0f, 6f, 0f, 6f);
        btn.update(() -> btn.setChecked(checked.get()));
        return cell;
    }

    // =========================================================================
    // PIXEL / COLOR MATH HELPERS
    // =========================================================================

    private static String sanitize(String value, String[] allowed, String fallback){
        if(value != null){
            for(String s : allowed){
                if(s.equals(value)) return s;
            }
        }
        return fallback;
    }

    private static String hex6(int rgb){
        return String.format("%06x", rgb & 0xffffff);
    }

    private static Color rgbColor(int rgb){
        return new Color(((rgb >> 16) & 0xff) / 255f, ((rgb >> 8) & 0xff) / 255f, (rgb & 0xff) / 255f, 1f);
    }

    private static int colorToRgb(Color c){
        int r = Mathf.clamp(Math.round(c.r * 255f), 0, 255);
        int g = Mathf.clamp(Math.round(c.g * 255f), 0, 255);
        int b = Mathf.clamp(Math.round(c.b * 255f), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    private static int[] unpackRgb(int rgb){
        return new int[]{(rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff};
    }

    private static float lerp(float a, float b, float t){
        return a + (b - a) * t;
    }

    private static float posMod(float v, float m){
        float r = v % m;
        return r < 0f ? r + m : r;
    }

    private static void putPixel(byte[] buf, int idx, int r, int g, int b, int a){
        buf[idx] = (byte)Mathf.clamp(r, 0, 255);
        buf[idx + 1] = (byte)Mathf.clamp(g, 0, 255);
        buf[idx + 2] = (byte)Mathf.clamp(b, 0, 255);
        buf[idx + 3] = (byte)Mathf.clamp(a, 0, 255);
    }

    private static void blendOverlay(byte[] buf, int idx, int sr, int sg, int sb, float sa){
        float da = (buf[idx + 3] & 0xff) / 255f;
        float outA = sa + da * (1f - sa);
        if(outA <= 0.001f) return;
        float dr = buf[idx] & 0xff;
        float dg = buf[idx + 1] & 0xff;
        float db = buf[idx + 2] & 0xff;
        int rr = Math.round((sr * sa + dr * da * (1f - sa)) / outA);
        int rg = Math.round((sg * sa + dg * da * (1f - sa)) / outA);
        int rb = Math.round((sb * sa + db * da * (1f - sa)) / outA);
        putPixel(buf, idx, rr, rg, rb, Math.round(outA * 255f));
    }

    private static float distToSegment(float px, float py, float x0, float y0, float x1, float y1){
        float vx = x1 - x0, vy = y1 - y0;
        float len2 = vx * vx + vy * vy;
        if(len2 <= 1e-6f) return (float)Math.hypot(px - x0, py - y0);
        float t = Mathf.clamp(((px - x0) * vx + (py - y0) * vy) / len2, 0f, 1f);
        float dx = px - (x0 + t * vx);
        float dy = py - (y0 + t * vy);
        return (float)Math.hypot(dx, dy);
    }

    private static int sampleBilinear(Pixmap p, float fx, float fy){
        int x0 = Mathf.clamp((int)Math.floor(fx), 0, p.width - 1);
        int y0 = Mathf.clamp((int)Math.floor(fy), 0, p.height - 1);
        int x1 = Math.min(p.width - 1, x0 + 1);
        int y1 = Math.min(p.height - 1, y0 + 1);
        float tx = Mathf.clamp(fx - x0, 0f, 1f);
        float ty = Mathf.clamp(fy - y0, 0f, 1f);

        int c00 = p.get(x0, y0), c10 = p.get(x1, y0);
        int c01 = p.get(x0, y1), c11 = p.get(x1, y1);

        int r = bilerpChan(c00 >>> 24, c10 >>> 24, c01 >>> 24, c11 >>> 24, tx, ty);
        int g = bilerpChan(c00 >>> 16, c10 >>> 16, c01 >>> 16, c11 >>> 16, tx, ty);
        int b = bilerpChan(c00 >>> 8,  c10 >>> 8,  c01 >>> 8,  c11 >>> 8,  tx, ty);
        int a = bilerpChan(c00,        c10,        c01,        c11,        tx, ty);
        return (r << 24) | (g << 16) | (b << 8) | a;
    }

    private static int bilerpChan(int c00, int c10, int c01, int c11, float tx, float ty){
        float top = lerp(c00 & 0xff, c10 & 0xff, tx);
        float bot = lerp(c01 & 0xff, c11 & 0xff, tx);
        return Mathf.clamp(Math.round(lerp(top, bot, ty)), 0, 255);
    }

    private static int alphaOver(int dst, int src){
        float sa = (src & 0xff) / 255f;
        float da = (dst & 0xff) / 255f;
        float outA = sa + da * (1f - sa);
        if(outA <= 0.001f) return 0;
        int sr = (src >>> 24) & 0xff, sg = (src >>> 16) & 0xff, sb = (src >>> 8) & 0xff;
        int dr = (dst >>> 24) & 0xff, dg = (dst >>> 16) & 0xff, db = (dst >>> 8) & 0xff;
        int r = Mathf.clamp(Math.round((sr * sa + dr * da * (1f - sa)) / outA), 0, 255);
        int g = Mathf.clamp(Math.round((sg * sa + dg * da * (1f - sa)) / outA), 0, 255);
        int b = Mathf.clamp(Math.round((sb * sa + db * da * (1f - sa)) / outA), 0, 255);
        int a = Mathf.clamp(Math.round(outA * 255f), 0, 255);
        return (r << 24) | (g << 16) | (b << 8) | a;
    }

    public static float[] rgbToHsl(int r, int g, int b){
        float rf = r / 255f, gf = g / 255f, bf = b / 255f;
        float max = Math.max(rf, Math.max(gf, bf));
        float min = Math.min(rf, Math.min(gf, bf));
        float h = 0f, s = 0f, l = (max + min) * 0.5f;
        if(max != min){
            float d = max - min;
            s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
            if(max == rf) h = (gf - bf) / d + (gf < bf ? 6f : 0f);
            else if(max == gf) h = (bf - rf) / d + 2f;
            else h = (rf - gf) / d + 4f;
            h *= 60f;
        }
        return new float[]{h, s, l};
    }

    public static int hslToRgb(float h, float s, float l){
        h = ((h % 360f) + 360f) % 360f;
        s = Mathf.clamp(s, 0f, 1f);
        l = Mathf.clamp(l, 0f, 1f);
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs(((h / 60f) % 2f) - 1f));
        float m = l - c * 0.5f;
        float r = 0f, g = 0f, b = 0f;
        if(h < 60f){ r = c; g = x; }
        else if(h < 120f){ r = x; g = c; }
        else if(h < 180f){ g = c; b = x; }
        else if(h < 240f){ g = x; b = c; }
        else if(h < 300f){ r = x; b = c; }
        else{ r = c; b = x; }
        int ri = Mathf.clamp(Math.round((r + m) * 255f), 0, 255);
        int gi = Mathf.clamp(Math.round((g + m) * 255f), 0, 255);
        int bi = Mathf.clamp(Math.round((b + m) * 255f), 0, 255);
        return (ri << 16) | (gi << 8) | bi;
    }
}
