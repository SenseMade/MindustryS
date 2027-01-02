package mindustry.desktop;

import arc.*;
import arc.backend.sdl.*;
import arc.backend.sdl.jni.*;
import arc.util.*;
import mindustry.core.*;

/**
 * Isolates Windows DWM-composited borderless fullscreen handling and SDL drawable/viewport
 * resynchronization so {@link DesktopLauncher} stays concise and easy to rebase on upstream.
 */
final class WindowsBorderlessHelper{
    @FunctionalInterface
    interface ResizeCallback{
        void resize(int width, int height);
    }

    private boolean windowsBorderlessFullscreen = false;
    private boolean savedWindowWasMaximized = true;
    private @Nullable int[] targetBorderlessRect = null;
    private long borderlessVerifyUntilMs = 0L;
    private long lastBorderlessReapplyMs = 0L;
    private final int[] drawableSizeScratch = new int[2];
    private boolean sdlUpdateSizeLookupDone = false;
    private @Nullable java.lang.reflect.Method sdlUpdateSizeMethod = null;

    void applyStartupHints(){
        if(!OS.isWindows) return;
        try{
            // Keep borderless windows composited cleanly across Alt+Tab and allow native OS IME candidate UI.
            SDL.SDL_SetHint("SDL_VIDEO_MINIMIZE_ON_FOCUS_LOSS", "0");
            SDL.SDL_SetHint("SDL_IME_SHOW_UI", "1");
        }catch(Throwable ignored){
        }
    }

    boolean isFullscreen(){
        return windowsBorderlessFullscreen;
    }

    private void applyBorderlessRect(long window, int flags, int[] rect){
        // Avoid SDL_WINDOW_FULLSCREEN_DESKTOP exact-monitor bounds on Windows so dGPU OpenGL drivers
        // remain in DWM composition (smooth Alt+Tab switching + visible IME candidate popups).
        if((flags & SDL.SDL_WINDOW_FULLSCREEN) != 0){
            SDL.SDL_SetWindowFullscreen(window, 0);
        }
        if((flags & (SDL.SDL_WINDOW_MAXIMIZED | SDL.SDL_WINDOW_MINIMIZED)) != 0){
            SDL.SDL_RestoreWindow(window);
        }
        SDL.SDL_SetWindowBordered(window, false);
        SDL.SDL_SetWindowPosition(window, rect[0], rect[1]);
        SDL.SDL_SetWindowSize(window, rect[2], rect[3]);
        // Re-apply position after size in case Windows adjusted coordinates on cross-DPI monitor switches.
        SDL.SDL_SetWindowPosition(window, rect[0], rect[1]);
    }

    private void invokeSdlGraphicsUpdateSize(SdlGraphics graphics, int logicalW, int logicalH){
        if(!sdlUpdateSizeLookupDone){
            sdlUpdateSizeLookupDone = true;
            try{
                java.lang.reflect.Method m = SdlGraphics.class.getDeclaredMethod("updateSize", int.class, int.class);
                m.setAccessible(true);
                sdlUpdateSizeMethod = m;
            }catch(Throwable t){
                Log.warn("Unable to access SdlGraphics.updateSize: @", t.getMessage());
            }
        }
        if(sdlUpdateSizeMethod != null){
            try{
                sdlUpdateSizeMethod.invoke(graphics, logicalW, logicalH);
                return;
            }catch(Throwable ignored){
            }
        }
        if(Core.gl20 != null && drawableSizeScratch[0] > 0 && drawableSizeScratch[1] > 0){
            arc.graphics.Gl.viewport(0, 0, drawableSizeScratch[0], drawableSizeScratch[1]);
        }
    }

    /**
     * Guards against startup/fullscreen Win32 DWM &amp; SDL resize races where {@code SdlGraphics} or
     * {@code glViewport} stays stuck at a smaller pre-resize / restored size while the OS window is
     * already fullscreen (which renders the game into a small bottom-left rectangle on a black screen).
     */
    void syncDrawableViewport(boolean forceSync, boolean clientLoaded, ResizeCallback resizeCallback){
        if(!OS.isWindows || !(Core.app instanceof SdlApplication sdl) || !(Core.graphics instanceof SdlGraphics gfx)){
            return;
        }
        long window = sdl.getWindow();
        if(window == 0L) return;

        try{
            SDL.SDL_GL_GetDrawableSize(window, drawableSizeScratch);
            int dw = drawableSizeScratch[0];
            int dh = drawableSizeScratch[1];

            if(windowsBorderlessFullscreen && targetBorderlessRect != null){
                long now = Time.millis();
                if(now <= borderlessVerifyUntilMs){
                    int flags = SDL.SDL_GetWindowFlags(window);
                    boolean maximized = (flags & SDL.SDL_WINDOW_MAXIMIZED) != 0;
                    boolean minimized = (flags & SDL.SDL_WINDOW_MINIMIZED) != 0;
                    if(ForkQoL.needsBorderlessRectReapply(dw, dh, targetBorderlessRect, maximized, minimized)
                        && (now - lastBorderlessReapplyMs >= 120L)){
                        lastBorderlessReapplyMs = now;
                        applyBorderlessRect(window, flags, targetBorderlessRect);
                        SDL.SDL_GL_GetDrawableSize(window, drawableSizeScratch);
                        dw = drawableSizeScratch[0];
                        dh = drawableSizeScratch[1];
                        forceSync = true;
                    }
                }
            }

            if(dw <= 0 || dh <= 0) return;

            int curLogicalW = gfx.getWidth();
            int curLogicalH = gfx.getHeight();
            int curBackW = gfx.getBackBufferWidth();
            int curBackH = gfx.getBackBufferHeight();
            int[] activeBorderlessTarget = windowsBorderlessFullscreen ? targetBorderlessRect : null;
            int[] desiredLogical = ForkQoL.computeSyncedLogicalSize(
                dw, dh, curLogicalW, curLogicalH, curBackW, curBackH, activeBorderlessTarget
            );
            if(desiredLogical == null) return;

            boolean gfxOutOfSync = forceSync
                || curBackW != dw
                || curBackH != dh
                || curLogicalW != desiredLogical[0]
                || curLogicalH != desiredLogical[1];

            if(gfxOutOfSync){
                invokeSdlGraphicsUpdateSize(gfx, desiredLogical[0], desiredLogical[1]);
                resizeCallback.resize(gfx.getWidth(), gfx.getHeight());
            }else if(clientLoaded && Core.scene != null
                && (Math.round(Core.scene.getWidth()) != curLogicalW || Math.round(Core.scene.getHeight()) != curLogicalH)){
                resizeCallback.resize(curLogicalW, curLogicalH);
            }
        }catch(Throwable ignored){
        }
    }

    /**
     * Attempts Windows DWM borderless fullscreen toggle. Returns {@code true} if handled, or
     * {@code null} when the caller should fall back to {@code super.setFullscreen(fullscreen)}.
     */
    @Nullable Boolean trySetFullscreen(boolean fullscreen, boolean clientLoaded, ResizeCallback resizeCallback){
        if(!OS.isWindows || !(Core.app instanceof SdlApplication sdl)){
            return null;
        }
        long window = sdl.getWindow();
        if(window == 0L){
            return null;
        }

        try{
            SDL.SDL_SetHint("SDL_VIDEO_MINIMIZE_ON_FOCUS_LOSS", "0");
            SDL.SDL_SetHint("SDL_IME_SHOW_UI", "1");

            int flags = SDL.SDL_GetWindowFlags(window);
            int displayIdx = Math.max(0, SDL.SDL_GetWindowDisplayIndex(window));

            if(fullscreen){
                if(!windowsBorderlessFullscreen){
                    savedWindowWasMaximized = (flags & SDL.SDL_WINDOW_MAXIMIZED) != 0;
                }

                int numDisplays = Math.max(1, SDL.SDL_GetNumVideoDisplays());
                if(displayIdx >= numDisplays) displayIdx = 0;
                int[][] allBounds = new int[numDisplays][4];
                boolean targetValid = false;
                for(int i = 0; i < numDisplays; i++){
                    int[] b = new int[4];
                    if(SDL.SDL_GetDisplayBounds(i, b) == 0 && b[2] > 0 && b[3] > 0){
                        allBounds[i] = b;
                        if(i == displayIdx) targetValid = true;
                    }
                }
                if(!targetValid){
                    return null;
                }

                int[] rect = ForkQoL.computeDwmBorderlessRect(displayIdx, allBounds);
                if(rect == null){
                    return null;
                }

                applyBorderlessRect(window, flags, rect);

                windowsBorderlessFullscreen = true;
                targetBorderlessRect = rect;
                borderlessVerifyUntilMs = Time.millis() + 2500L;
                lastBorderlessReapplyMs = Time.millis();
                syncDrawableViewport(true, clientLoaded, resizeCallback);
                return Boolean.TRUE;
            }else{
                if((flags & SDL.SDL_WINDOW_FULLSCREEN) != 0){
                    SDL.SDL_SetWindowFullscreen(window, 0);
                }
                SDL.SDL_SetWindowBordered(window, true);

                int[] usable = new int[4];
                if(SDL.SDL_GetDisplayUsableBounds(displayIdx, usable) == 0 && usable[2] > 0 && usable[3] > 0){
                    int rw = Math.max(Math.min(900, usable[2]), Math.round(usable[2] * 0.82f));
                    int rh = Math.max(Math.min(700, usable[3]), Math.round(usable[3] * 0.82f));
                    int rx = usable[0] + Math.max(0, (usable[2] - rw) / 2);
                    int ry = usable[1] + Math.max(0, (usable[3] - rh) / 2);
                    SDL.SDL_SetWindowSize(window, rw, rh);
                    SDL.SDL_SetWindowPosition(window, rx, ry);
                }
                if(savedWindowWasMaximized){
                    SDL.SDL_MaximizeWindow(window);
                }

                windowsBorderlessFullscreen = false;
                targetBorderlessRect = null;
                borderlessVerifyUntilMs = 0L;
                syncDrawableViewport(true, clientLoaded, resizeCallback);
                return Boolean.TRUE;
            }
        }catch(Throwable t){
            Log.warn("Windows DWM borderless fullscreen fallback: @", t.getMessage());
            windowsBorderlessFullscreen = false;
            targetBorderlessRect = null;
            borderlessVerifyUntilMs = 0L;
            return null;
        }
    }
}
