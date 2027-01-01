package mindustry.mod;

import arc.*;
import arc.func.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.mod.Mods.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.entities.bullet.*;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Engine-boundary Mod Fault Quarantine (Crash Protection).
 * <p>
 * Isolates runtime exceptions and binary-linkage errors thrown by mod-owned blocks, units,
 * bullets, event listeners, and mod {@code init()} hooks so a faulty or outdated mod pauses
 * cleanly instead of crashing an active match. Vanilla engine entities and listeners are never
 * wrapped or hidden.
 */
public final class ModFaultQuarantine{
    public enum Phase{
        modInit("init"),
        event("event"),
        blockUpdate("update"),
        blockDraw("draw"),
        unitUpdate("update"),
        unitDraw("draw"),
        bulletUpdate("update"),
        bulletDraw("draw");

        public final String tag;

        Phase(String tag){
            this.tag = tag;
        }
    }

    public static final class FaultRecord{
        public final String key;
        public final String modName;
        public final String targetName;
        public final Phase phase;
        public final Object targetRef;
        public final Set<Object> quarantineSet;

        public volatile int totalStrikes;
        public volatile int windowStrikes;
        public volatile long windowStartMs;
        public volatile long lastFaultMs;
        public volatile boolean quarantined;
        public volatile String errorSummary = "";
        public volatile String stackTrace = "";

        FaultRecord(String key, String modName, String targetName, Phase phase, Object targetRef, Set<Object> quarantineSet){
            this.key = key;
            this.modName = modName;
            this.targetName = targetName;
            this.phase = phase;
            this.targetRef = targetRef;
            this.quarantineSet = quarantineSet;
        }
    }

    public static final int STRIKE_THRESHOLD = 3;
    public static final long STRIKE_WINDOW_MS = 5000L;
    private static final long TOAST_COOLDOWN_MS = 3500L;

    public static volatile boolean hasAnyQuarantined = false;

    private static final Set<Object> quarantinedBlockUpdates = ConcurrentHashMap.newKeySet();
    private static final Set<Object> quarantinedBlockDraws = ConcurrentHashMap.newKeySet();
    private static final Set<Object> quarantinedUnitUpdates = ConcurrentHashMap.newKeySet();
    private static final Set<Object> quarantinedUnitDraws = ConcurrentHashMap.newKeySet();
    private static final Set<Object> quarantinedBulletUpdates = ConcurrentHashMap.newKeySet();
    private static final Set<Object> quarantinedBulletDraws = ConcurrentHashMap.newKeySet();
    private static final Set<Object> quarantinedEvents = ConcurrentHashMap.newKeySet();
    private static final Set<Object> quarantinedInits = ConcurrentHashMap.newKeySet();

    private static final ConcurrentHashMap<String, FaultRecord> records = new ConcurrentHashMap<>();
    private static final Object recordLock = new Object();
    private static volatile long lastToastMs = 0L;

    private static boolean eventsFieldLookupDone = false;
    private static @Nullable Field eventsMapField = null;
    private static boolean hooksInstalled = false;

    private ModFaultQuarantine(){
    }

    public static void init(){
        if(hooksInstalled) return;
        hooksInstalled = true;
        Events.on(ClientLoadEvent.class, e -> Core.app.post(ModFaultQuarantine::wrapModEventListeners));
        Events.on(WorldLoadEvent.class, e -> wrapModEventListeners());
    }

    /** Fast check for whether a Throwable is a fatal JVM condition that must never be caught. */
    public static boolean isFatalJvmError(Throwable t){
        return t instanceof OutOfMemoryError || t instanceof ThreadDeath;
    }

    /** Linkage errors (NoSuchMethodError, NoClassDefFoundError, etc.) fail every tick and quarantine immediately. */
    public static boolean isImmediateQuarantineError(Throwable t){
        return t instanceof LinkageError;
    }

    /** Safely runs a mod's {@code init()} hook during startup when quarantine is enabled. */
    public static void runModInit(LoadedMod mod){
        if(mod == null || mod.main == null) return;
        if(!ForkQoL.modFaultQuarantine){
            Vars.mods.contextRun(mod, () -> mod.main.init());
            return;
        }
        try{
            mod.main.init();
        }catch(Throwable t){
            if(isFatalJvmError(t)) throw (Error)t;
            recordFault(mod.main, Phase.modInit, mod.meta != null ? mod.meta.name : mod.name, "Mod.init()", t, quarantinedInits, true);
        }
    }

    /** Hot-path Building.update() guard (zero allocation, skips vanilla blocks completely). */
    public static void runBuildingUpdate(Building b){
        Block block = b.block;
        if(block == null || block.minfo.mod == null || !ForkQoL.modFaultQuarantine){
            b.update();
            return;
        }
        if(hasAnyQuarantined && quarantinedBlockUpdates.contains(block)) return;
        try{
            b.update();
        }catch(Throwable t){
            if(isFatalJvmError(t)) throw (Error)t;
            recordFault(block, Phase.blockUpdate, block.minfo.mod.name, block.name, t, quarantinedBlockUpdates, false);
        }
    }

    /** Hot-path Block.drawBase(tile) guard (zero allocation, skips vanilla blocks completely). */
    public static void runBlockDrawBase(Block block, Tile tile){
        if(block == null || block.minfo.mod == null || !ForkQoL.modFaultQuarantine){
            if(block != null) block.drawBase(tile);
            return;
        }
        if(hasAnyQuarantined && quarantinedBlockDraws.contains(block)) return;
        try{
            block.drawBase(tile);
        }catch(Throwable t){
            if(isFatalJvmError(t)) throw (Error)t;
            recordFault(block, Phase.blockDraw, block.minfo.mod.name, block.name, t, quarantinedBlockDraws, false);
        }
    }

    /** Hot-path Unit.update() guard (zero allocation, skips vanilla units completely). */
    public static void runUnitUpdate(Unit u){
        UnitType type = u.type;
        if(type == null || type.minfo.mod == null || !ForkQoL.modFaultQuarantine){
            u.update();
            return;
        }
        if(hasAnyQuarantined && quarantinedUnitUpdates.contains(type)) return;
        try{
            u.update();
        }catch(Throwable t){
            if(isFatalJvmError(t)) throw (Error)t;
            recordFault(type, Phase.unitUpdate, type.minfo.mod.name, type.name, t, quarantinedUnitUpdates, false);
        }
    }

    /** Hot-path Bullet.update() guard (zero allocation, skips vanilla bullets completely). */
    public static void runBulletUpdate(Bullet b){
        BulletType type = b.type;
        if(type == null || !ForkQoL.modFaultQuarantine || !isModObject(type)){
            b.update();
            return;
        }
        if(hasAnyQuarantined && quarantinedBulletUpdates.contains(type)) return;
        try{
            b.update();
        }catch(Throwable t){
            if(isFatalJvmError(t)) throw (Error)t;
            recordFault(type, Phase.bulletUpdate, resolveModNameForObject(type), type.getClass().getSimpleName(), t, quarantinedBulletUpdates, false);
        }
    }

    /** Hot-path EntityGroup.update() dispatcher for single-threaded fallback paths. */
    public static void runEntityUpdate(Entityc e){
        if(!ForkQoL.modFaultQuarantine){
            e.update();
            return;
        }
        if(e instanceof Building b){
            runBuildingUpdate(b);
        }else if(e instanceof Unit u){
            runUnitUpdate(u);
        }else if(e instanceof Bullet bl){
            runBulletUpdate(bl);
        }else{
            e.update();
        }
    }

    /** Hot-path Drawc.draw() guard for modded units and bullets. */
    public static void runEntityDraw(Drawc d){
        if(!ForkQoL.modFaultQuarantine){
            d.draw();
            return;
        }
        if(d instanceof Unit u){
            UnitType type = u.type;
            if(type == null || type.minfo.mod == null){
                u.draw();
                return;
            }
            if(hasAnyQuarantined && quarantinedUnitDraws.contains(type)) return;
            try{
                u.draw();
            }catch(Throwable t){
                if(isFatalJvmError(t)) throw (Error)t;
                recordFault(type, Phase.unitDraw, type.minfo.mod.name, type.name, t, quarantinedUnitDraws, false);
            }
        }else if(d instanceof Bullet b){
            BulletType type = b.type;
            if(type == null || !isModObject(type)){
                b.draw();
                return;
            }
            if(hasAnyQuarantined && quarantinedBulletDraws.contains(type)) return;
            try{
                b.draw();
            }catch(Throwable t){
                if(isFatalJvmError(t)) throw (Error)t;
                recordFault(type, Phase.bulletDraw, resolveModNameForObject(type), type.getClass().getSimpleName(), t, quarantinedBulletDraws, false);
            }
        }else{
            d.draw();
        }
    }

    /**
     * Scans {@link Events}'s listener map and wraps any mod-originated {@link Cons} listeners
     * (Java mod classloader or JS Rhino closures) in quarantine wrappers without touching vanilla listeners.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static int wrapModEventListeners(){
        if(!ForkQoL.modFaultQuarantine || Vars.mods == null) return 0;
        ObjectMap<Object, Seq<Cons<?>>> map = getEventsMap();
        if(map == null) return 0;

        int wrapped = 0;
        Seq<Object> keysToUpgrade = null;
        for(var entry : map.entries()){
            Object eventKey = entry.key;
            Seq<Cons<?>> list = entry.value;
            if(list == null || list.isEmpty()) continue;

            boolean wrappedInList = false;
            String eventName = eventKey instanceof Class<?> cls ? cls.getSimpleName() : String.valueOf(eventKey);
            for(int i = 0; i < list.size; i++){
                Cons<?> listener = list.items[i];
                if(listener == null || listener instanceof QuarantinedEventCons) continue;
                if(isModObject(listener)){
                    String modName = resolveModNameForObject(listener);
                    list.items[i] = new QuarantinedEventCons(listener, modName, eventName);
                    wrapped++;
                    wrappedInList = true;
                }
            }
            // Upgrade backing Seq so Events.remove(Event.class, originalListener) still finds wrapped delegates
            if(wrappedInList && !(list instanceof QuarantineAwareSeq)){
                if(keysToUpgrade == null) keysToUpgrade = new Seq<>(4);
                keysToUpgrade.add(eventKey);
            }
        }
        if(keysToUpgrade != null){
            for(int i = 0; i < keysToUpgrade.size; i++){
                Object k = keysToUpgrade.get(i);
                Seq<Cons<?>> list = map.get(k);
                if(list != null && !(list instanceof QuarantineAwareSeq)){
                    map.put(k, new QuarantineAwareSeq<>(list));
                }
            }
        }
        return wrapped;
    }

    /** Wraps an arbitrary listener directly (used by unit tests and direct registration helpers). */
    public static <T> Cons<T> wrapEventListener(Cons<T> delegate, String modName, String eventName){
        return new QuarantinedEventCons<>(delegate, modName, eventName);
    }

    public static boolean isModObject(Object obj){
        if(obj == null) return false;
        Class<?> cls = obj.getClass();
        ClassLoader cl = cls.getClassLoader();
        if(Vars.mods != null && cl != null){
            ClassLoader modLoader = Vars.mods.mainLoader();
            ClassLoader cur = cl;
            while(cur != null){
                if(cur == modLoader || cur instanceof ModClassLoader){
                    return true;
                }
                cur = cur.getParent();
            }
        }
        String name = cls.getName();
        if(name.startsWith("rhino.") || name.startsWith("org.mozilla.javascript.") || name.startsWith("adapter")){
            return true;
        }
        // Rhino InterfaceAdapter wraps JS callbacks in java.lang.reflect.Proxy ($Proxy...) on Java 17+
        if(java.lang.reflect.Proxy.isProxyClass(cls)){
            try{
                Object handler = java.lang.reflect.Proxy.getInvocationHandler(obj);
                if(handler != null && handler != obj){
                    return isModObject(handler);
                }
            }catch(Throwable ignored){
            }
        }
        return false;
    }

    static String resolveModNameForObject(Object obj){
        if(obj == null) return "unknown-mod";
        Class<?> cls = obj.getClass();
        if(Vars.mods != null){
            // Match via LoadedMod.loader or main class package prefix
            ClassLoader objCl = cls.getClassLoader();
            String clsName = cls.getName();
            for(LoadedMod m : Vars.mods.list()){
                if(m == null) continue;
                if(m.loader != null && m.loader == objCl){
                    return m.meta != null ? m.meta.name : m.name;
                }
                if(m.main != null){
                    Package mp = m.main.getClass().getPackage();
                    if(mp != null && !mp.getName().isEmpty() && clsName.startsWith(mp.getName() + ".")){
                        return m.meta != null ? m.meta.name : m.name;
                    }
                }
            }
        }
        String name = cls.getName();
        if(name.startsWith("rhino.") || name.startsWith("org.mozilla.") || name.startsWith("adapter")){
            return "mod-script";
        }
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** Records a fault strike and transitions the hook into quarantine once threshold or linkage error is reached. */
    public static FaultRecord recordFault(
        Object targetRef,
        Phase phase,
        String modName,
        String targetName,
        Throwable error,
        Set<Object> quarantineSet,
        boolean forceImmediate
    ){
        long now = Time.millis();
        String safeMod = (modName == null || modName.isEmpty()) ? "unknown-mod" : modName;
        String safeTarget = (targetName == null || targetName.isEmpty()) ? "hook" : targetName;
        String key = safeMod + "|" + safeTarget + "|" + phase.tag;

        boolean newlyQuarantined = false;
        FaultRecord rec;
        synchronized(recordLock){
            rec = records.get(key);
            if(rec == null){
                rec = new FaultRecord(key, safeMod, safeTarget, phase, targetRef, quarantineSet);
                records.put(key, rec);
            }
            if(rec.windowStartMs == 0L || (now - rec.windowStartMs) > STRIKE_WINDOW_MS){
                rec.windowStartMs = now;
                rec.windowStrikes = 1;
            }else{
                rec.windowStrikes++;
            }
            rec.totalStrikes++;
            rec.lastFaultMs = now;
            rec.errorSummary = formatErrorSummary(error);
            rec.stackTrace = formatStackTrace(error);

            boolean shouldQuarantine = forceImmediate
                || isImmediateQuarantineError(error)
                || rec.windowStrikes >= STRIKE_THRESHOLD;

            if(shouldQuarantine && !rec.quarantined){
                rec.quarantined = true;
                quarantineSet.add(targetRef);
                hasAnyQuarantined = true;
                newlyQuarantined = true;
            }
        }

        if(newlyQuarantined){
            Log.err("[ModQuarantine] Quarantined @ · @ (@) after @ strike(s): @",
                safeMod, safeTarget, phase.tag, rec.totalStrikes, rec.errorSummary);
            Log.err(error);
            notifyUserQuarantined(rec);
        }else if(rec.totalStrikes == 1){
            Log.warn("[ModQuarantine] Caught fault in @ · @ (@): @",
                safeMod, safeTarget, phase.tag, rec.errorSummary);
        }
        return rec;
    }

    private static void notifyUserQuarantined(FaultRecord rec){
        if(Vars.headless || Core.app == null) return;
        long now = Time.millis();
        if(now - lastToastMs < TOAST_COOLDOWN_MS) return;
        lastToastMs = now;

        Core.app.post(() -> {
            if(Vars.ui == null) return;
            String msg = Core.bundle != null && Core.bundle.has("modquarantine.toast")
                ? Core.bundle.format("modquarantine.toast", rec.modName, rec.targetName, rec.phase.tag)
                : ("Quarantined faulty mod: " + rec.modName + " (" + rec.targetName + " " + rec.phase.tag + ")");
            if(Vars.state != null && Vars.state.isGame() && Vars.ui.hudfrag != null){
                Vars.ui.hudfrag.showToast(Icon.warning, msg);
            }else{
                Vars.ui.showInfoFade("[scarlet]" + msg);
            }
        });
    }

    public static Seq<FaultRecord> getRecords(){
        Seq<FaultRecord> out = new Seq<>();
        synchronized(recordLock){
            for(FaultRecord r : records.values()){
                out.add(r);
            }
        }
        out.sort((a, b) -> {
            if(a.quarantined != b.quarantined) return a.quarantined ? -1 : 1;
            return Long.compare(b.lastFaultMs, a.lastFaultMs);
        });
        return out;
    }

    public static int quarantinedCount(){
        int count = 0;
        synchronized(recordLock){
            for(FaultRecord r : records.values()){
                if(r.quarantined) count++;
            }
        }
        return count;
    }

    public static int totalRecordCount(){
        return records.size();
    }

    /** Un-quarantines a single fault record and resets its strikes so the user can retry it. */
    public static boolean retry(String key){
        if(key == null) return false;
        synchronized(recordLock){
            FaultRecord rec = records.remove(key);
            if(rec == null) return false;
            rec.quarantined = false;
            rec.quarantineSet.remove(rec.targetRef);
            recomputeHasAnyQuarantinedLocked();
            return true;
        }
    }

    /** Clears all quarantined entries and strike records. */
    public static void clearAll(){
        synchronized(recordLock){
            records.clear();
            quarantinedBlockUpdates.clear();
            quarantinedBlockDraws.clear();
            quarantinedUnitUpdates.clear();
            quarantinedUnitDraws.clear();
            quarantinedBulletUpdates.clear();
            quarantinedBulletDraws.clear();
            quarantinedEvents.clear();
            quarantinedInits.clear();
            hasAnyQuarantined = false;
        }
    }

    private static void recomputeHasAnyQuarantinedLocked(){
        hasAnyQuarantined = !quarantinedBlockUpdates.isEmpty()
            || !quarantinedBlockDraws.isEmpty()
            || !quarantinedUnitUpdates.isEmpty()
            || !quarantinedUnitDraws.isEmpty()
            || !quarantinedBulletUpdates.isEmpty()
            || !quarantinedBulletDraws.isEmpty()
            || !quarantinedEvents.isEmpty()
            || !quarantinedInits.isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static @Nullable ObjectMap<Object, Seq<Cons<?>>> getEventsMap(){
        if(!eventsFieldLookupDone){
            eventsFieldLookupDone = true;
            try{
                Field f = Events.class.getDeclaredField("events");
                f.setAccessible(true);
                eventsMapField = f;
            }catch(Throwable t){
                Log.warn("[ModQuarantine] Could not inspect Events map: @", t.getMessage());
            }
        }
        if(eventsMapField == null) return null;
        try{
            return (ObjectMap<Object, Seq<Cons<?>>>)eventsMapField.get(null);
        }catch(Throwable t){
            return null;
        }
    }

    private static String formatErrorSummary(@Nullable Throwable t){
        if(t == null) return "Unknown error";
        String type = t.getClass().getSimpleName();
        String msg = t.getMessage();
        if(msg == null || msg.trim().isEmpty()) return type;
        String clean = msg.replace('\r', ' ').replace('\n', ' ').trim();
        if(clean.length() > 140) clean = clean.substring(0, 137) + "...";
        return type + ": " + clean;
    }

    private static String formatStackTrace(@Nullable Throwable t){
        if(t == null) return "";
        StringWriter sw = new StringWriter(512);
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private static final class QuarantinedEventCons<T> implements Cons<T>{
        final Cons<T> delegate;
        final String modName;
        final String eventName;

        QuarantinedEventCons(Cons<T> delegate, String modName, String eventName){
            this.delegate = delegate;
            this.modName = modName;
            this.eventName = eventName;
        }

        @Override
        public void get(T event){
            if(!ForkQoL.modFaultQuarantine){
                delegate.get(event);
                return;
            }
            if(hasAnyQuarantined && quarantinedEvents.contains(this)) return;
            try{
                delegate.get(event);
            }catch(Throwable t){
                if(isFatalJvmError(t)) throw (Error)t;
                recordFault(this, Phase.event, modName, eventName, t, quarantinedEvents, false);
            }
        }

        @Override
        public boolean equals(Object o){
            if(this == o) return true;
            if(o instanceof QuarantinedEventCons<?> other){
                return delegate == other.delegate || (delegate != null && delegate.equals(other.delegate));
            }
            return delegate == o || (delegate != null && delegate.equals(o));
        }

        @Override
        public int hashCode(){
            return delegate != null ? delegate.hashCode() : 0;
        }
    }

    /**
     * Drop-in {@link Seq} subclass used in {@link Events}'s listener map so
     * {@code Events.remove(Event.class, originalListener)} cleanly removes wrapped mod listeners.
     */
    static final class QuarantineAwareSeq<T> extends Seq<T>{
        QuarantineAwareSeq(Seq<T> source){
            super(source);
        }

        @Override
        public boolean remove(T value, boolean identity){
            if(super.remove(value, identity)) return true;
            if(value != null){
                for(int i = 0; i < size; i++){
                    if(items[i] instanceof QuarantinedEventCons<?> q && (q.delegate == value || (!identity && value.equals(q.delegate)))){
                        remove(i);
                        return true;
                    }
                }
            }
            return false;
        }
    }
}
