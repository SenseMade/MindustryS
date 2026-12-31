package mindustry.ui.sidebar;

import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.graphics.*;

/**
 * Shared layout metrics, palette, chamfered-geometry primitives, and fitted icon helpers
 * for the MindustryS Left Command Sidebar and its modular panels.
 */
public final class SidebarTheme{
    public static final float RAIL_WIDTH = 46f;
    public static final float DIVIDER_WIDTH = 2f;
    public static final float DRAWER_WIDTH = 300f;
    public static final float FRAME_BORDER = 2f;
    public static final float TOTAL_WIDTH = RAIL_WIDTH + DIVIDER_WIDTH + DRAWER_WIDTH + FRAME_BORDER;
    public static final float HEADER_HEIGHT = 62f;
    public static final float HEADER_RIGHT_GAP = 38f;

    public static final Color DIVIDER_COLOR = new Color(0.86f, 0.88f, 0.92f, 0.45f);
    public static final Color INFO_ALERT_COLOR = Color.valueOf("6ee7b7");
    public static final Color ON_GREEN_COLOR = new Color(0.42f, 0.84f, 0.56f, 1f);

    public static final String NOTIF_COLOR_RED = "ff3838";
    public static final String NOTIF_COLOR_GOLD = "ffd37f";
    public static final String NOTIF_COLOR_MINT = "6ee7b7";
    public static final String NOTIF_COLOR_SKY = "7cc6ff";
    public static final String NOTIF_COLOR_VIOLET = "c49bff";
    public static final String NOTIF_COLOR_CORAL = "ff8a65";
    public static final String NOTIF_COLOR_WHITE = "eef2f8";

    public static final String[] NOTIF_PRESET_HEXES = {
        NOTIF_COLOR_RED,
        NOTIF_COLOR_GOLD,
        NOTIF_COLOR_MINT,
        NOTIF_COLOR_SKY,
        NOTIF_COLOR_VIOLET,
        NOTIF_COLOR_CORAL,
        NOTIF_COLOR_WHITE
    };

    public static final String[] NOTIF_PRESET_NAMES = {
        "Red", "Gold", "Mint", "Sky", "Violet", "Coral", "White"
    };

    private static final String[] NOTIF_PRESET_KEYS = {
        "sidebar.color.red", "sidebar.color.gold", "sidebar.color.mint", "sidebar.color.sky",
        "sidebar.color.violet", "sidebar.color.coral", "sidebar.color.white"
    };

    public static String localizedPresetName(int idx){
        if(idx < 0 || idx >= NOTIF_PRESET_NAMES.length) return "";
        return arc.Core.bundle != null ? arc.Core.bundle.get(NOTIF_PRESET_KEYS[idx], NOTIF_PRESET_NAMES[idx]) : NOTIF_PRESET_NAMES[idx];
    }

    private SidebarTheme(){}

    public static Color alertSeverityColor(@Nullable SidebarAlerts.Severity severity){
        if(severity == SidebarAlerts.Severity.critical) return Pal.health;
        if(severity == SidebarAlerts.Severity.warning) return Pal.accent;
        return INFO_ALERT_COLOR;
    }

    public static String defaultHexForSeverity(@Nullable SidebarAlerts.Severity severity){
        if(severity == SidebarAlerts.Severity.critical) return NOTIF_COLOR_RED;
        if(severity == SidebarAlerts.Severity.warning) return NOTIF_COLOR_GOLD;
        return NOTIF_COLOR_MINT;
    }

    /** Normalizes a hex string to 6 lowercase RGB hex chars, or returns {@code null} if invalid. */
    public static @Nullable String normalizeHex6(@Nullable String raw){
        if(raw == null) return null;
        String s = raw.trim();
        if(s.startsWith("#")) s = s.substring(1);
        if(s.length() == 8) s = s.substring(0, 6);
        if(s.length() != 6) return null;
        for(int i = 0; i < 6; i++){
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if(!ok) return null;
        }
        return s.toLowerCase(java.util.Locale.ROOT);
    }

    public static Color parseNotifColor(@Nullable String hex, Color fallback){
        String norm = normalizeHex6(hex);
        if(norm == null) return fallback;
        try{
            return Color.valueOf(norm);
        }catch(Throwable ignored){
            return fallback;
        }
    }

    public static boolean isPresetNotifHex(@Nullable String hex){
        String norm = normalizeHex6(hex);
        if(norm == null) return false;
        for(int i = 0; i < NOTIF_PRESET_HEXES.length; i++){
            if(NOTIF_PRESET_HEXES[i].equals(norm)) return true;
        }
        return false;
    }

    /** Centered diamond-only ping icon (no top pointer triangle), scaled to fill the icon slot. */
    public static final Drawable PING_DIAMOND_ICON = new BaseDrawable(){
        {
            setMinWidth(32f);
            setMinHeight(32f);
        }

        @Override
        public void draw(float x, float y, float width, float height){
            Color fg = Tmp.c2.set(Draw.getColor());
            float cx = x + width * 0.5f;
            float cy = y + height * 0.5f;
            float sz = Math.min(width, height);
            float rad = sz * 0.44f;

            Draw.color(Tmp.c1.set(fg).mul(0.26f, 0.26f, 0.26f, 1f));
            Lines.stroke(Math.max(Scl.scl(2.8f), sz * 0.24f));
            Lines.poly(cx, cy, 4, rad, 0f);

            Draw.color(fg);
            Lines.stroke(Math.max(Scl.scl(1.5f), sz * 0.13f));
            Lines.poly(cx, cy, 4, rad, 0f);
            Draw.color(fg);
        }
    };

    public static void fillBottomRightChamferedRect(float x, float y, float w, float h, float cut){
        if(w <= 0f || h <= 0f) return;
        float c = Math.min(Math.max(0f, cut), Math.min(w, h));
        Fill.crect(x, y + c, w, h - c);
        Fill.crect(x, y, w - c, c);
        if(c > 0f){
            Fill.tri(x + w - c, y, x + w - c, y + c, x + w, y + c);
        }
    }

    public static void fillOctagonRect(float x, float y, float w, float h, float cut){
        if(w <= 0f || h <= 0f) return;
        float c = Math.min(Math.max(0f, cut), Math.min(w, h) * 0.45f);
        Fill.crect(x + c, y, w - c * 2f, h);
        Fill.crect(x, y + c, c, h - c * 2f);
        Fill.crect(x + w - c, y + c, c, h - c * 2f);
        if(c > 0f){
            Fill.tri(x, y + c, x + c, y + c, x + c, y);
            Fill.tri(x + w - c, y, x + w - c, y + c, x + w, y + c);
            Fill.tri(x + w - c, y + h, x + w - c, y + h - c, x + w, y + h - c);
            Fill.tri(x, y + h - c, x + c, y + h - c, x + c, y + h);
        }
    }

    public static void strokeOctagonRect(float x, float y, float w, float h, float cut, float stroke){
        if(w <= stroke || h <= stroke) return;
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0) * 0.45f);
        Lines.stroke(stroke);
        Lines.beginLine();
        Lines.linePoint(x0 + c, y0);
        Lines.linePoint(x1 - c, y0);
        Lines.linePoint(x1, y0 + c);
        Lines.linePoint(x1, y1 - c);
        Lines.linePoint(x1 - c, y1);
        Lines.linePoint(x0 + c, y1);
        Lines.linePoint(x0, y1 - c);
        Lines.linePoint(x0, y0 + c);
        Lines.endLine(true);
    }

    /** Exact-fit icon element that bypasses TextureRegionDrawable double-scaling so icons never exceed cards. */
    public static Element createFittedIconElement(@Nullable TextureRegion sprite, @Nullable Drawable fallback, Color tint, float iconSize){
        Element el = new Element(){
            @Override
            public void draw(){
                float maxSz = Math.min(Scl.scl(iconSize), Math.min(width, height));
                if(maxSz <= 0.5f) return;
                float cx = x + width * 0.5f;
                float cy = y + height * 0.5f;
                Draw.color(tint.r, tint.g, tint.b, tint.a * parentAlpha);
                TextureRegion reg = (sprite != null && sprite.found()) ? sprite
                    : (fallback instanceof TextureRegionDrawable trd && trd.getRegion() != null && trd.getRegion().found() ? trd.getRegion() : null);
                if(reg != null){
                    float rw = Math.max(1f, reg.width);
                    float rh = Math.max(1f, reg.height);
                    float sc = maxSz / Math.max(rw, rh);
                    Draw.rect(reg, cx, cy, rw * sc, rh * sc);
                }else if(fallback != null){
                    fallback.draw(cx - maxSz * 0.5f, cy - maxSz * 0.5f, maxSz, maxSz);
                }
                Draw.reset();
            }
        };
        el.touchable = Touchable.disabled;
        return el;
    }
}
