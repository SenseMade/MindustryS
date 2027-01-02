package mindustry.ui;

import arc.*;
import arc.func.*;
import arc.input.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.util.*;

import java.lang.reflect.*;

/**
 * Global engine-level guard against Arc {@code SdlInput} / {@link TextField} IME composition deadlocks.
 *
 * <p>In Arc's {@code TextFieldClickListener}, whenever {@code field.imeData != null}, mouse clicks
 * ({@code touchDown}/{@code clicked}), navigation/shortcut keys ({@code keyDown}), and Backspace/Delete
 * ({@code keyTyped}) are all blocked. If the OS IME commits text without a trailing empty
 * {@code SDL_TEXTEDITING("")}, or if the field loses focus / is mutated via {@code setText} / Alt+Tabs
 * while composing, {@code imeData} remains stranded non-null — leaving uncommitted "dead text" and
 * permanently freezing clicks, cursor movement, and editing on that {@link TextField}.
 *
 * <p>This guard protects <b>every</b> {@link TextField} in the active {@link Scene} (chat, console,
 * schematic search, dialogs, map editor, logic, and mods).
 */
public final class ImeInputGuard{
    private static @Nullable Boolc nativeImeResetCallback;
    private static @Nullable Scene installedScene;
    private static @Nullable InputListener captureListener;
    private static @Nullable TextField lastFocusedField;
    private static boolean lastWindowInBackground = false;
    private static long enterConsumedFrame = -1L;
    private static long escapeConsumedFrame = -1L;

    // Cached reflective accessors for Arc's package-private SdlInput$1ImeData fields.
    private static @Nullable Class<?> cachedImeClass;
    private static @Nullable Field cachedLastSetTextField;
    private static @Nullable Field cachedRealTextField;
    private static @Nullable Field cachedCursorField;

    private ImeInputGuard(){
    }

    /**
     * Registers a desktop/SDL callback to reset native OS text-input state.
     * The boolean parameter is {@code true} when a {@link TextField} remains focused (stop + restart
     * text input so IME flushes its composition session), or {@code false} when blurred (stop only).
     */
    public static void setNativeImeResetCallback(@Nullable Boolc callback){
        nativeImeResetCallback = callback;
    }

    /** Resets static state (intended for headless unit tests). */
    public static void resetForTests(){
        if(installedScene != null && captureListener != null && installedScene.root != null){
            installedScene.root.removeCaptureListener(captureListener);
        }
        installedScene = null;
        captureListener = null;
        lastFocusedField = null;
        lastWindowInBackground = false;
        enterConsumedFrame = -1L;
        escapeConsumedFrame = -1L;
        nativeImeResetCallback = null;
    }

    /**
     * Must be called once per frame (e.g. from {@code ClientLauncher.update}) before UI shortcuts run.
     * Installs the scene capture listener if needed and sanitizes stale/stranded {@code imeData}.
     */
    public static void update(boolean windowInBackground){
        Scene scene = Core.scene;
        if(scene == null){
            lastFocusedField = null;
            lastWindowInBackground = windowInBackground;
            return;
        }

        ensureCaptureListenerInstalled(scene);

        Element focus = scene.getKeyboardFocus();
        TextField currentField = (focus instanceof TextField tf) ? tf : null;

        // 1. If keyboard focus moved away from a TextField, restore uncommitted ghost text and clear imeData.
        if(lastFocusedField != null && lastFocusedField != currentField){
            boolean hadIme = clearImeState(lastFocusedField, true);
            if(currentField != null){
                // Switching directly from TextField A -> TextField B: flush OS IME composition cleanly.
                resetNativeIme(true);
            }else if(hadIme){
                resetNativeIme(false);
            }
        }

        // 2. Window lost/regained OS focus (Alt+Tab): never leave stranded IME composition behind.
        if(windowInBackground && !lastWindowInBackground){
            if(currentField != null){
                clearImeState(currentField, true);
            }
            resetNativeIme(false);
        }else if(!windowInBackground && lastWindowInBackground){
            if(currentField != null){
                clearStaleImeOnly(currentField);
                resetNativeIme(true);
            }
        }

        // 3. If the currently focused TextField has stale imeData (e.g. IME committed text or setText()
        //    mutated the text without a trailing empty SDL_TEXTEDITING), immediately clear imeData so
        //    Backspace, Delete, arrows, shortcuts, and mouse clicks never freeze.
        if(currentField != null){
            clearStaleImeOnly(currentField);
        }

        lastFocusedField = currentField;
        lastWindowInBackground = windowInBackground;
    }

    private static void ensureCaptureListenerInstalled(Scene scene){
        if(installedScene == scene && captureListener != null) return;
        if(installedScene != null && captureListener != null && installedScene.root != null){
            installedScene.root.removeCaptureListener(captureListener);
        }
        installedScene = scene;
        captureListener = new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button != KeyCode.mouseLeft) return false;

                Element focus = scene.getKeyboardFocus();
                TextField focusedField = (focus instanceof TextField tf) ? tf : null;
                TextField clickedField = findAncestorTextField(event.targetActor);

                // Clicking outside the focused field: immediately flush any active IME on the old field.
                if(focusedField != null && focusedField != clickedField && focusedField.imeData != null){
                    clearImeState(focusedField, true);
                    resetNativeIme(clickedField != null);
                }

                // Clicking ON a TextField that has stranded or active imeData:
                // Arc's TextFieldClickListener.touchDown returns early whenever imeData != null,
                // blocking focus and cursor placement. Clear it before the field receives touchDown.
                if(clickedField != null && clickedField.imeData != null){
                    boolean wasFocused = (clickedField == focusedField);
                    if(!wasFocused){
                        // Stranded imeData on an unfocused field: restore pre-edit ghost text & unlock clicks.
                        clearImeState(clickedField, true);
                        resetNativeIme(true);
                    }else if(isImeDataStale(clickedField)){
                        clickedField.imeData = null;
                    }else{
                        // User explicitly clicked inside the active box to place cursor: end composition cleanly.
                        clickedField.imeData = null;
                        clickedField.clearSelection();
                        resetNativeIme(true);
                    }
                }
                return false;
            }

            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                Element focus = scene.getKeyboardFocus();
                if(!(focus instanceof TextField tf) || tf.imeData == null) return false;

                // If text already diverged from imeData.lastSetText, imeData is stale — unlock keys immediately.
                if(isImeDataStale(tf)){
                    tf.imeData = null;
                    return false;
                }

                // Active IME composition in progress:
                if(keycode == KeyCode.enter){
                    // Mark Enter as consumed by IME commit so Chat/Console doesn't submit/close on the same frame.
                    enterConsumedFrame = currentFrameId();
                    return false;
                }
                if(keycode == KeyCode.escape){
                    // Cancel ONLY the active IME composition (restoring pre-edit text) instead of closing chat/dialog.
                    clearImeState(tf, true);
                    resetNativeIme(true);
                    escapeConsumedFrame = currentFrameId();
                    event.stop();
                    return true;
                }
                return false;
            }

            @Override
            public boolean keyTyped(InputEvent event, char character){
                Element focus = scene.getKeyboardFocus();
                if(!(focus instanceof TextField tf) || tf.imeData == null) return false;

                // If imeData is already stale (committed text without trailing empty EditEvent), unlock Backspace/Delete immediately.
                if(isImeDataStale(tf)){
                    tf.imeData = null;
                }
                return false;
            }
        };
        if(scene.root != null){
            scene.root.addCaptureListener(captureListener);
        }
    }

    /**
     * Returns {@code true} if {@code field} currently has active (non-stale) IME composition text.
     */
    public static boolean isActivelyComposing(@Nullable TextField field){
        return field != null && field.imeData != null && !isImeDataStale(field);
    }

    /**
     * Returns {@code true} if {@code Enter} on the current frame was consumed by an active IME composition
     * and therefore should NOT trigger chat/console submission or sidebar dismissal.
     */
    public static boolean isEnterBlockedByIme(@Nullable TextField field){
        if(enterConsumedFrame == currentFrameId()) return true;
        return isActivelyComposing(field);
    }

    /**
     * Returns {@code true} if {@code Escape} on the current frame already cancelled an active IME composition
     * and therefore should NOT close the sidebar or dialog.
     */
    public static boolean wasEscapeConsumedByIme(){
        return escapeConsumedFrame == currentFrameId();
    }

    /**
     * Clears {@code field.imeData} if its {@code lastSetText} no longer matches {@code field.getText()}
     * (exact same staleness check as Arc's {@code SdlInput.handleFieldCandidate}, applied proactively).
     */
    public static boolean clearStaleImeOnly(@Nullable TextField field){
        if(field == null || field.imeData == null) return false;
        if(isImeDataStale(field)){
            field.imeData = null;
            return true;
        }
        return false;
    }

    /**
     * Clears any IME state on {@code field}. When {@code restoreUncommittedText} is {@code true} and the
     * field still displays uncommitted pre-edit ghost text ({@code field.getText() == imeData.lastSetText}),
     * restores the pre-edit {@code realText} and {@code cursor} and clears selection.
     *
     * @return {@code true} if {@code field.imeData} was non-null and cleared.
     */
    public static boolean clearImeState(@Nullable TextField field, boolean restoreUncommittedText){
        if(field == null || field.imeData == null) return false;
        Object ime = field.imeData;
        field.imeData = null;

        if(restoreUncommittedText){
            ImeFields info = readImeFields(ime);
            if(info != null && info.lastSetText != null && info.lastSetText == field.getText()){
                String restored = info.realText != null ? info.realText : "";
                field.setText(restored);
                field.clearSelection();
                int safeCursor = Math.max(0, Math.min(info.cursor, restored.length()));
                field.setCursorPosition(safeCursor);
            }
        }
        return true;
    }

    /**
     * Returns {@code true} when {@code field.imeData} has a known {@code lastSetText} that no longer
     * refers to {@code field.getText()} (meaning text was committed or mutated externally).
     */
    static boolean isImeDataStale(@Nullable TextField field){
        if(field == null || field.imeData == null) return false;
        ImeFields info = readImeFields(field.imeData);
        if(info == null) return false;
        // Exact reference check matching Arc's SdlInput.handleFieldCandidate (line 57):
        // if lastSetText != field.getText(), the text has already been committed or changed.
        return info.lastSetText != field.getText();
    }

    private static @Nullable TextField findAncestorTextField(@Nullable Element actor){
        Element cur = actor;
        while(cur != null){
            if(cur instanceof TextField tf) return tf;
            cur = cur.parent;
        }
        return null;
    }

    private static void resetNativeIme(boolean keepTextInputActive){
        Boolc cb = nativeImeResetCallback;
        if(cb != null){
            try{
                cb.get(keepTextInputActive);
            }catch(Throwable ignored){
            }
        }
    }

    private static long currentFrameId(){
        return Core.graphics != null ? Core.graphics.getFrameId() : 0L;
    }

    private static final class ImeFields{
        final @Nullable String lastSetText;
        final @Nullable String realText;
        final int cursor;

        ImeFields(@Nullable String lastSetText, @Nullable String realText, int cursor){
            this.lastSetText = lastSetText;
            this.realText = realText;
            this.cursor = cursor;
        }
    }

    private static @Nullable ImeFields readImeFields(Object imeData){
        if(imeData == null) return null;
        try{
            Class<?> cls = imeData.getClass();
            if(cls != cachedImeClass){
                cachedLastSetTextField = findDeclaredField(cls, "lastSetText");
                cachedRealTextField = findDeclaredField(cls, "realText");
                cachedCursorField = findDeclaredField(cls, "cursor");
                cachedImeClass = cls;
            }
            if(cachedLastSetTextField == null) return null;
            String lastSet = (String)cachedLastSetTextField.get(imeData);
            String realText = cachedRealTextField != null ? (String)cachedRealTextField.get(imeData) : null;
            int cursor = cachedCursorField != null ? cachedCursorField.getInt(imeData) : 0;
            return new ImeFields(lastSet, realText, cursor);
        }catch(Throwable ignored){
            return null;
        }
    }

    private static @Nullable Field findDeclaredField(Class<?> cls, String name){
        for(Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()){
            try{
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            }catch(NoSuchFieldException ignored){
            }
        }
        return null;
    }
}
