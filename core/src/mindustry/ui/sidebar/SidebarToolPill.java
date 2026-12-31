package mindustry.ui.sidebar;

import arc.graphics.*;
import arc.scene.style.*;
import arc.util.*;
import mindustry.graphics.*;

/**
 * Structured compact status pill rendered on the left screen edge while the sidebar is collapsed.
 * Tools can either construct a fresh instance or mutate and reuse a single pooled instance for zero GC overhead.
 */
public final class SidebarToolPill{
    public static final int MAX_TEXT_LENGTH = 64;

    public String text = "";
    public @Nullable Drawable icon;
    public Color accentColor = Pal.accent;
    public boolean visible = true;
    public @Nullable Runnable onClick;
    public @Nullable String subtitle;

    public SidebarToolPill(){
    }

    public SidebarToolPill(String text){
        this.text = text == null ? "" : text;
    }

    public SidebarToolPill(@Nullable Drawable icon, String text, @Nullable Color accentColor){
        this.icon = icon;
        this.text = text == null ? "" : text;
        if(accentColor != null) this.accentColor = accentColor;
    }

    public static SidebarToolPill of(String text){
        return new SidebarToolPill(text);
    }

    public static SidebarToolPill of(@Nullable Drawable icon, String text, @Nullable Color accentColor){
        return new SidebarToolPill(icon, text, accentColor);
    }

    public SidebarToolPill text(@Nullable String text){
        this.text = text == null ? "" : text;
        return this;
    }

    public SidebarToolPill icon(@Nullable Drawable icon){
        this.icon = icon;
        return this;
    }

    public SidebarToolPill color(@Nullable Color accentColor){
        this.accentColor = accentColor != null ? accentColor : Pal.accent;
        return this;
    }

    public SidebarToolPill visible(boolean visible){
        this.visible = visible;
        return this;
    }

    public SidebarToolPill onClick(@Nullable Runnable onClick){
        this.onClick = onClick;
        return this;
    }

    public SidebarToolPill subtitle(@Nullable String subtitle){
        this.subtitle = subtitle;
        return this;
    }

    public String sanitizedText(){
        if(text == null) return "";
        String t = text.replace('\n', ' ').replace('\r', ' ').trim();
        if(t.length() > MAX_TEXT_LENGTH){
            return t.substring(0, MAX_TEXT_LENGTH - 1) + "\u2026";
        }
        return t;
    }

    public boolean isDisplayable(){
        return visible && !sanitizedText().isEmpty();
    }
}
