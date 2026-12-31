package mindustry.ui.sidebar;

import arc.scene.ui.*;
import arc.util.*;
import mindustry.core.*;

/**
 * Runtime context passed to every {@link SidebarTool} lifecycle callback.
 * Provides clean sidebar navigation, input focus, scroll helpers, and alert integration.
 */
public interface SidebarToolContext{
    /** @return the unique ID of the tool receiving this context. */
    String id();

    /** @return true if the sidebar drawer is currently expanded. */
    boolean isExpanded();

    /** @return true if this tool is the currently active tab. */
    boolean isActive();

    /** @return true if the sidebar drawer is visible on screen and currently showing this tool. */
    boolean isVisibleInDrawer();

    /** Opens the sidebar directly to this tool's drawer. */
    default void open(){
        open(false);
    }

    /** Opens the sidebar to this tool's drawer, optionally focusing its primary input field. */
    void open(boolean focusInput);

    /** Collapses the sidebar drawer (unless pinned). */
    void close();

    /** Pins or unpins the sidebar open. */
    void setPinned(boolean pinned);

    /** @return true if the sidebar is currently pinned open. */
    boolean isPinned();

    /** Requests keyboard focus for a text input inside this tool. */
    void focusField(@Nullable TextField field);

    /** Releases keyboard focus if it currently resides inside the sidebar. */
    void blurInputs();

    /** Snaps a scroll pane immediately to its bottom without animated rolling. */
    void snapScrollBottom(@Nullable ScrollPane pane);

    /** Smoothly scrolls a scroll pane to its bottom. */
    void scrollToBottom(@Nullable ScrollPane pane);

    /** Applies the sidebar's safe hover-based scroll focus guard to a scroll pane. */
    void guardScrollFocus(@Nullable ScrollPane pane);

    /** Requests a redraw/re-sync of the drawer header (title, icon, and header action buttons). */
    void refreshHeader();

    /** Requests a refresh of collapsed-edge status pills. */
    void refreshPills();

    /** Posts a custom notification into the MindustryS Watcher alert feed. */
    default void notifyAlert(String title, @Nullable String detail, SidebarAlerts.Severity severity){
        SidebarAlerts a = alerts();
        if(a != null && title != null && !title.isEmpty()){
            a.recordCustomEventAlert("tool:" + id() + ":" + title,
                severity == null ? SidebarAlerts.Severity.info : severity,
                title, detail == null ? "" : detail, null, false, Float.NaN, Float.NaN);
        }
    }

    /** @return the shared sidebar alert engine, or null if unavailable. */
    @Nullable SidebarAlerts alerts();

    /** @return logical width of the sidebar drawer content area. */
    default float drawerWidth(){
        return SidebarTheme.DRAWER_WIDTH;
    }

    /** @return logical height of the chamfered drawer header overlay. */
    default float headerHeight(){
        return SidebarTheme.HEADER_HEIGHT;
    }
}
