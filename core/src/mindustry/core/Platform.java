package mindustry.core;

import arc.*;
import arc.files.*;
import arc.math.*;
import arc.struct.*;
import arc.util.serialization.*;
import mindustry.mod.*;
import mindustry.net.*;
import mindustry.net.Net.*;
import mindustry.type.*;
import mindustry.ui.FileChooser.*;
import rhino.*;

import java.net.*;

public interface Platform{

    /** Dynamically creates a class loader for a jar file. This loader must be child-first. */
    default ClassLoader loadJar(Fi jar, ClassLoader parent) throws Exception{
        return new URLClassLoader(new URL[]{jar.file().toURI().toURL()}, parent){
            static{
                registerAsParallelCapable();
            }

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException{
                //check for loaded state
                Class<?> loadedClass;
                //lock per class name
                synchronized(getClassLoadingLock(name)){
                    //check for loaded state
                    loadedClass = findLoadedClass(name);
                    if(loadedClass == null){
                        try{
                            //try to load own class first
                            loadedClass = findClass(name);
                        }catch(ClassNotFoundException ignored){
                        }
                    }
                }

                //use parent if not found
                if(loadedClass == null){
                    return parent.loadClass(name);
                }

                if(resolve){
                    resolveClass(loadedClass);
                }
                return loadedClass;
            }
        };
    }

    /** Steam: Update lobby visibility.*/
    default void updateLobby(){}

    /** Steam: Show multiplayer friend invite dialog.*/
    default void inviteFriends(){}

    /** Steam: Share a map on the workshop.*/
    default void publish(Publishable pub){}

    /** Steam: View a listing on the workshop.*/
    default void viewListing(Publishable pub){}

    /** Steam: View a listing on the workshop by an ID.*/
    default void viewListingID(String mapid){}

    /** Steam: Return external workshop maps to be loaded.*/
    default Seq<Fi> getWorkshopContent(Class<? extends Publishable> type){
        return new Seq<>(0);
    }

    /** Steam: Open workshop for maps.*/
    default void openWorkshop(){}

    /** Get the networking implementation.*/
    default NetProvider getNet(){
        return new ArcNetProvider();
    }

    /** Gets the scripting implementation. */
    default Scripts createScripts(){
        return new Scripts();
    }

    default Context getScriptContext(){
        Context context = Context.getCurrentContext();
        if(context == null) context = Context.enter();
        context.setOptimizationLevel(9);
        return context;
    }

    /** Update discord RPC. */
    default void updateRPC(){
    }

    /** Must be a base64 string 8 bytes in length. */
    default String getUUID(){
        String uuid = Core.settings.getString("uuid", "");
        if(uuid.isEmpty()){
            byte[] result = new byte[8];
            new Rand().nextBytes(result);
            uuid = new String(Base64Coder.encode(result));
            Core.settings.put("uuid", uuid);
            return uuid;
        }
        return uuid;
    }

    /** Only used for iOS: open the share menu for a map or save. */
    default void shareFile(Fi file){
    }

    /** Do not call directly; use the builder pattern in {@link mindustry.ui.FileChooser}. */
    default void showFileChooser(FileChooserParams params){
        throw new IllegalArgumentException("Not implemented on this platform!");
    }

    /** Hide the app. Android only. */
    default void hide(){
    }

    /** Forces the app into landscape mode.*/
    default void beginForceLandscape(){
    }

    /** Stops forcing the app into landscape orientation.*/
    default void endForceLandscape(){
    }

    /** Returns true if the application window is currently unfocused, minimized, or in the background. */
    default boolean isWindowInBackground(){
        return mindustry.Vars.control != null && mindustry.Vars.control.isWindowInBackground();
    }

    /** Returns the highest active monitor refresh rate in Hz (used to cap Main Menu FPS). */
    default int getMonitorMaxRefreshRate(){
        return mindustry.ClientLauncher.menuUnlimitedCapFps;
    }

    /** Requests OS user attention (e.g. flashes the taskbar icon orange on Windows) while in the background. */
    default void flashTaskbar(){
    }

    /** Dynamically updates the OS window/taskbar icon at runtime when supported by the desktop backend. */
    default void setWindowIcon(arc.graphics.Pixmap icon){
    }

    /**
     * Toggles fullscreen mode using the platform's optimal borderless presentation path.
     * On Windows, avoids exact-monitor-rect SDL fullscreen so dGPU OpenGL drivers stay in DWM composition
     * (smooth Alt+Tab switching matching hybrid mode and visible OS IME candidate popups).
     */
    default boolean setFullscreen(boolean fullscreen){
        return Core.graphics != null && Core.graphics.setFullscreen(fullscreen);
    }

    /** Returns whether the application window is currently in fullscreen / borderless fullscreen mode. */
    default boolean isFullscreen(){
        return Core.graphics != null && Core.graphics.isFullscreen();
    }

    interface FileWriter{
        void write(Fi file) throws Throwable;
    }
}
