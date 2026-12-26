package mindustry.async;

import arc.audio.*;
import arc.func.*;
import arc.graphics.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.entities.*;
import mindustry.entities.bullet.*;
import mindustry.game.*;
import mindustry.gen.*;

import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;

/**
 * Shared worker pool, thread-local scratch buffers, and deterministic deferred side-effect buffers
 * for running Mindustry logic-frame passes across multiple CPU cores.
 *
 * Uses a zero-allocation spin-then-park reusable barrier pool with per-worker generation counters
 * for minimal fork-join latency across the multiple barriers per simulation tick, with lock-free
 * sequential fallback if called reentrantly or concurrently from a background async thread.
 */
public final class ParallelContext{
    private static final int WORKER_COUNT = MultiCoreConfig.workerThreads;
    private static final int WORKER_SPIN_ITERS = 300;
    private static final int CALLER_SPIN_ITERS = 400;

    private static final int MODE_RANGE = 1;
    private static final int MODE_TASKS = 2;
    private static final int MODE_DUAL = 3;

    private static final ThreadLocal<Scratch> localScratch = ThreadLocal.withInitial(Scratch::new);
    private static final ThreadLocal<SideEffectBuffer> activeBuffer = new ThreadLocal<>();

    private static final int maxWorkers = WORKER_COUNT + 1;
    private static final SideEffectBuffer[] sliceBuffers = new SideEffectBuffer[maxWorkers * 4];

    // Zero-allocation reusable barrier pool state
    private static final AtomicBoolean fastPoolBusy = new AtomicBoolean(false);
    private static final Thread[] workerThreads = new Thread[WORKER_COUNT];
    private static final AtomicInteger[] workerGen = new AtomicInteger[WORKER_COUNT];
    private static final AtomicBoolean[] workerParked = new AtomicBoolean[WORKER_COUNT];
    private static final AtomicInteger remainingWorkers = new AtomicInteger(0);
    private static final AtomicReference<Throwable> jobError = new AtomicReference<>();
    private static final AtomicInteger jobNextTask = new AtomicInteger(0);
    private static volatile Thread callerThread;
    private static volatile boolean callerParked;

    // Job parameters written strictly before releasing workerGen[w] and read strictly after acquiring workerGen[w]
    private static int jobMode;
    private static int jobBaseChunk;
    private static int jobRemainder;
    private static int jobTaskCount;
    private static boolean jobUseBuffers;
    private static @Nullable SliceTask jobSliceTask;
    private static @Nullable IndexedTask jobIndexedTask;
    private static @Nullable Runnable jobDualSecond;

    static{
        for(int i = 0; i < sliceBuffers.length; i++){
            sliceBuffers[i] = new SideEffectBuffer();
        }
        for(int w = 0; w < WORKER_COUNT; w++){
            final int workerIdx = w;
            workerGen[w] = new AtomicInteger(0);
            workerParked[w] = new AtomicBoolean(false);
            Thread t = new Thread(() -> workerLoop(workerIdx), "Mindustry-Worker-" + (w + 1));
            t.setDaemon(true);
            workerThreads[w] = t;
            t.start();
        }
    }

    private ParallelContext(){
    }

    private static void workerLoop(int workerIdx){
        final int sliceIndex = workerIdx + 1;
        final AtomicInteger myGen = workerGen[workerIdx];
        final AtomicBoolean myParked = workerParked[workerIdx];
        int seenGen = 0;

        while(true){
            int gen = myGen.get();
            if(gen == seenGen){
                int spins = 0;
                while((gen = myGen.get()) == seenGen && spins < WORKER_SPIN_ITERS){
                    Thread.onSpinWait();
                    spins++;
                }
                if(gen == seenGen){
                    myParked.set(true);
                    // Dekker re-check after volatile store prevents lost wakeups
                    gen = myGen.get();
                    if(gen == seenGen){
                        LockSupport.park();
                        myParked.set(false);
                        continue;
                    }
                    myParked.set(false);
                }
            }
            seenGen = gen;

            SideEffectBuffer buf = jobUseBuffers ? sliceBuffers[sliceIndex] : null;
            if(buf != null){
                buf.clear();
                activeBuffer.set(buf);
            }
            try{
                int mode = jobMode;
                if(mode == MODE_RANGE){
                    int base = jobBaseChunk;
                    int rem = jobRemainder;
                    int start = sliceIndex * base + Math.min(sliceIndex, rem);
                    int end = start + base + (sliceIndex < rem ? 1 : 0);
                    jobSliceTask.run(sliceIndex, start, end);
                }else if(mode == MODE_TASKS){
                    int total = jobTaskCount;
                    IndexedTask task = jobIndexedTask;
                    int idx;
                    while((idx = jobNextTask.getAndIncrement()) < total){
                        task.run(idx);
                    }
                }else if(mode == MODE_DUAL){
                    jobDualSecond.run();
                }
            }catch(Throwable t){
                jobError.compareAndSet(null, t);
            }finally{
                if(buf != null){
                    activeBuffer.remove();
                }
                Thread caller = callerThread;
                if(remainingWorkers.decrementAndGet() == 0){
                    if(callerParked && caller != null){
                        LockSupport.unpark(caller);
                    }
                }
            }
        }
    }

    private static void dispatchWorkers(int activeWorkers){
        callerThread = Thread.currentThread();
        callerParked = false;
        remainingWorkers.set(activeWorkers);
        for(int w = 0; w < activeWorkers; w++){
            workerGen[w].incrementAndGet();
            if(workerParked[w].get()){
                LockSupport.unpark(workerThreads[w]);
            }
        }
    }

    private static void awaitWorkers(){
        int spins = 0;
        while(remainingWorkers.get() > 0 && spins < CALLER_SPIN_ITERS){
            Thread.onSpinWait();
            spins++;
        }
        while(remainingWorkers.get() > 0){
            callerParked = true;
            // Dekker re-check after volatile store prevents lost wakeups
            if(remainingWorkers.get() > 0){
                LockSupport.park();
            }
            callerParked = false;
        }
    }

    /** @return thread-local scratch vectors/rects/color for the calling thread. */
    public static Scratch scratch(){
        return localScratch.get();
    }

    /** @return true if the calling thread is currently inside a parallel simulation pass. */
    public static boolean isInParallelPass(){
        return activeBuffer.get() != null;
    }

    /** Defers a main-thread side-effect action if inside a parallel pass, or runs immediately otherwise. */
    public static void defer(Runnable action){
        SideEffectBuffer buf = activeBuffer.get();
        if(buf != null){
            buf.actions.add(action);
        }else{
            action.run();
        }
    }

    /** Defers an Effect spawn if inside a parallel pass, copying the color immediately. */
    public static boolean tryDeferEffect(Effect effect, float x, float y, float rotation, Color color, @Nullable Object data){
        SideEffectBuffer buf = activeBuffer.get();
        if(buf == null) return false;
        buf.addEffect(effect, x, y, rotation, color, data);
        return true;
    }

    /** Defers a Bullet spawn using a pooled entry if inside a parallel pass (zero lambda allocation). */
    public static boolean tryDeferBullet(
        BulletType type, @Nullable Entityc owner, @Nullable Entityc shooter, Team team,
        float x, float y, float angle, float damage, float velocityScl, float lifetimeScl,
        @Nullable Object data, @Nullable Mover mover, float aimX, float aimY, @Nullable Teamc target,
        @Nullable Cons<Bullet> onCreated
    ){
        SideEffectBuffer buf = activeBuffer.get();
        if(buf == null) return false;
        buf.addBullet(type, owner, shooter, team, x, y, angle, damage, velocityScl, lifetimeScl, data, mover, aimX, aimY, target, onCreated);
        return true;
    }

    /** Plays a positional sound now on the main thread, or defers it if inside a parallel pass. */
    public static void playSound(Sound sound, float x, float y){
        SideEffectBuffer buf = activeBuffer.get();
        if(buf != null){
            buf.addSound(sound, x, y);
        }else{
            sound.at(x, y);
        }
    }

    /** Plays a positional sound with pitch and volume now, or defers it if inside a parallel pass. */
    public static void playSound(Sound sound, float x, float y, float pitch, float volume){
        SideEffectBuffer buf = activeBuffer.get();
        if(buf != null){
            buf.addSound(sound, x, y, pitch, volume);
        }else{
            sound.at(x, y, pitch, volume);
        }
    }

    /** Runs a single Runnable concurrently with the calling thread running the second task. */
    public static void runDual(Runnable first, Runnable second){
        if(!fastPoolBusy.compareAndSet(false, true)){
            Throwable err = null;
            try{
                first.run();
            }catch(Throwable t){
                err = t;
            }
            try{
                second.run();
            }catch(Throwable t){
                if(err == null) err = t;
            }
            if(err != null){
                throw err instanceof RuntimeException re ? re : new RuntimeException(err);
            }
            return;
        }

        Throwable mainErr = null;
        Throwable workerErr;
        try{
            jobMode = MODE_DUAL;
            jobUseBuffers = false;
            jobDualSecond = second;
            jobError.set(null);

            dispatchWorkers(1);
            try{
                first.run();
            }catch(Throwable t){
                mainErr = t;
            }
            awaitWorkers();
            workerErr = jobError.getAndSet(null);
        }finally{
            jobDualSecond = null;
            callerThread = null;
            fastPoolBusy.set(false);
        }

        Throwable err = mainErr != null ? mainErr : workerErr;
        if(err != null){
            throw err instanceof RuntimeException re ? re : new RuntimeException(err);
        }
    }

    /**
     * Partitions [0, totalCount) across up to {@code maxSlices} workers (main thread runs slice 0)
     * without buffering side effects.
     */
    public static void forEachRange(int totalCount, int minPerSlice, RangeTask task){
        forEachRange(totalCount, minPerSlice, false, (slice, start, end) -> task.run(start, end));
    }

    /**
     * Partitions [0, totalCount) across worker threads (main thread runs slice 0).
     * When {@code useBuffers} is true, side effects are buffered per slice and flushed deterministically in slice order.
     */
    public static void forEachRange(int totalCount, int minPerSlice, boolean useBuffers, SliceTask task){
        if(totalCount <= 0) return;

        int maxSlices = Math.min(WORKER_COUNT + 1, Math.max(1, totalCount / Math.max(1, minPerSlice)));
        if(maxSlices <= 1){
            task.run(0, 0, totalCount);
            return;
        }

        // If called reentrantly or concurrently from a background async thread while the main thread owns the pool,
        // execute directly on the calling thread instead of oversubscribing CPU cores.
        if(!fastPoolBusy.compareAndSet(false, true)){
            task.run(0, 0, totalCount);
            return;
        }

        int sliceCount = Math.min(maxSlices, sliceBuffers.length);
        int activeWorkers = sliceCount - 1;
        int baseChunk = totalCount / sliceCount;
        int remainder = totalCount % sliceCount;
        int slice0End = baseChunk + (remainder > 0 ? 1 : 0);

        Throwable err;
        try{
            jobMode = MODE_RANGE;
            jobBaseChunk = baseChunk;
            jobRemainder = remainder;
            jobUseBuffers = useBuffers;
            jobSliceTask = task;
            jobError.set(null);

            dispatchWorkers(activeWorkers);

            SideEffectBuffer buf0 = useBuffers ? sliceBuffers[0] : null;
            if(buf0 != null){
                buf0.clear();
                activeBuffer.set(buf0);
            }
            try{
                task.run(0, 0, slice0End);
            }catch(Throwable t){
                jobError.compareAndSet(null, t);
            }finally{
                if(buf0 != null){
                    activeBuffer.remove();
                }
            }

            awaitWorkers();
            err = jobError.getAndSet(null);
        }finally{
            jobSliceTask = null;
            callerThread = null;
            fastPoolBusy.set(false);
        }

        if(err != null){
            throw err instanceof RuntimeException re ? re : new RuntimeException(err);
        }

        if(useBuffers){
            for(int s = 0; s < sliceCount; s++){
                sliceBuffers[s].flush();
            }
        }
    }

    /** Executes an arbitrary array of independent tasks in parallel, flushing buffers if requested. */
    public static void runTasks(int taskCount, boolean useBuffers, IndexedTask task){
        if(taskCount <= 0) return;
        if(taskCount == 1){
            task.run(0);
            return;
        }

        if(!fastPoolBusy.compareAndSet(false, true)){
            for(int i = 0; i < taskCount; i++){
                task.run(i);
            }
            return;
        }

        // Cap active threads so tiny chunk counts don't over-subscribe wakeups
        int sliceCount = Math.min(Math.min(taskCount, Math.max(2, Math.min(WORKER_COUNT + 1, (taskCount + 1) / 2))), sliceBuffers.length);
        int activeWorkers = sliceCount - 1;

        Throwable err;
        try{
            jobMode = MODE_TASKS;
            jobTaskCount = taskCount;
            jobUseBuffers = useBuffers;
            jobIndexedTask = task;
            jobNextTask.set(0);
            jobError.set(null);

            dispatchWorkers(activeWorkers);

            SideEffectBuffer buf0 = useBuffers ? sliceBuffers[0] : null;
            if(buf0 != null){
                buf0.clear();
                activeBuffer.set(buf0);
            }
            try{
                int idx;
                while((idx = jobNextTask.getAndIncrement()) < taskCount){
                    task.run(idx);
                }
            }catch(Throwable t){
                jobError.compareAndSet(null, t);
            }finally{
                if(buf0 != null){
                    activeBuffer.remove();
                }
            }

            awaitWorkers();
            err = jobError.getAndSet(null);
        }finally{
            jobIndexedTask = null;
            callerThread = null;
            fastPoolBusy.set(false);
        }

        if(err != null){
            throw err instanceof RuntimeException re ? re : new RuntimeException(err);
        }

        if(useBuffers){
            for(int s = 0; s < sliceCount; s++){
                sliceBuffers[s].flush();
            }
        }
    }

    /** Thread-safe indexed replacement for {@code Geometry.findClosest(x, y, list)} on shared {@link Seq}s. */
    @SuppressWarnings("unchecked")
    public static <T extends Position> @Nullable T findClosest(float x, float y, Seq<T> list){
        T closest = null;
        float cdist = 0f;
        Object[] items = list.items;
        for(int i = 0, n = list.size; i < n; i++){
            T next = (T)items[i];
            if(next == null) continue;
            float dist = arc.math.Mathf.dst2(x, y, next.getX(), next.getY());
            if(closest == null || dist < cdist){
                closest = next;
                cdist = dist;
            }
        }
        return closest;
    }

    /** Thread-safe indexed replacement for {@code Geometry.findClosest(x, y, list, pred)} on shared {@link Seq}s. */
    @SuppressWarnings("unchecked")
    public static <T extends Position> @Nullable T findClosest(float x, float y, Seq<T> list, Boolf<T> pred){
        T closest = null;
        float cdist = 0f;
        Object[] items = list.items;
        for(int i = 0, n = list.size; i < n; i++){
            T next = (T)items[i];
            if(next == null || !pred.get(next)) continue;
            float dist = arc.math.Mathf.dst2(x, y, next.getX(), next.getY());
            if(closest == null || dist < cdist){
                closest = next;
                cdist = dist;
            }
        }
        return closest;
    }

    public interface RangeTask{
        void run(int start, int end);
    }

    public interface SliceTask{
        void run(int sliceIndex, int start, int end);
    }

    public interface IndexedTask{
        void run(int index);
    }

    public static final class Scratch{
        public final Vec2 v1 = new Vec2(), v2 = new Vec2(), v3 = new Vec2(), v4 = new Vec2(), v5 = new Vec2(), v6 = new Vec2();
        public final Rect r1 = new Rect(), r2 = new Rect(), r3 = new Rect();
        public final Color c1 = new Color();
    }

    private static final class EffectEntry{
        Effect effect;
        float x, y, rotation;
        final Color color = new Color();
        @Nullable Object data;
    }

    private static final class BulletEntry{
        BulletType type;
        @Nullable Entityc owner, shooter;
        Team team;
        float x, y, angle, damage, velocityScl, lifetimeScl, aimX, aimY;
        @Nullable Object data;
        @Nullable Mover mover;
        @Nullable Teamc target;
        @Nullable Cons<Bullet> onCreated;
    }

    private static final class SoundEntry{
        Sound sound;
        float x, y, pitch, volume;
        boolean hasPitchVol;
    }

    private static final class SideEffectBuffer{
        final Seq<Runnable> actions = new Seq<>(false, 64, Runnable.class);
        final Seq<EffectEntry> effects = new Seq<>(false, 64, EffectEntry.class);
        final Seq<BulletEntry> bullets = new Seq<>(false, 64, BulletEntry.class);
        final Seq<SoundEntry> sounds = new Seq<>(false, 64, SoundEntry.class);
        int effectCount = 0, bulletCount = 0, soundCount = 0;
        final Color flushColor = new Color();

        void addSound(Sound sound, float x, float y){
            SoundEntry entry;
            if(soundCount < sounds.size){
                entry = sounds.items[soundCount];
            }else{
                entry = new SoundEntry();
                sounds.add(entry);
            }
            entry.sound = sound;
            entry.x = x;
            entry.y = y;
            entry.hasPitchVol = false;
            soundCount++;
        }

        void addSound(Sound sound, float x, float y, float pitch, float volume){
            SoundEntry entry;
            if(soundCount < sounds.size){
                entry = sounds.items[soundCount];
            }else{
                entry = new SoundEntry();
                sounds.add(entry);
            }
            entry.sound = sound;
            entry.x = x;
            entry.y = y;
            entry.pitch = pitch;
            entry.volume = volume;
            entry.hasPitchVol = true;
            soundCount++;
        }

        void addEffect(Effect effect, float x, float y, float rotation, Color color, @Nullable Object data){
            EffectEntry entry;
            if(effectCount < effects.size){
                entry = effects.items[effectCount];
            }else{
                entry = new EffectEntry();
                effects.add(entry);
            }
            entry.effect = effect;
            entry.x = x;
            entry.y = y;
            entry.rotation = rotation;
            entry.color.set(color);
            entry.data = data;
            effectCount++;
        }

        void addBullet(
            BulletType type, @Nullable Entityc owner, @Nullable Entityc shooter, Team team,
            float x, float y, float angle, float damage, float velocityScl, float lifetimeScl,
            @Nullable Object data, @Nullable Mover mover, float aimX, float aimY, @Nullable Teamc target,
            @Nullable Cons<Bullet> onCreated
        ){
            BulletEntry entry;
            if(bulletCount < bullets.size){
                entry = bullets.items[bulletCount];
            }else{
                entry = new BulletEntry();
                bullets.add(entry);
            }
            entry.type = type;
            entry.owner = owner;
            entry.shooter = shooter;
            entry.team = team;
            entry.x = x;
            entry.y = y;
            entry.angle = angle;
            entry.damage = damage;
            entry.velocityScl = velocityScl;
            entry.lifetimeScl = lifetimeScl;
            entry.data = data;
            entry.mover = mover;
            entry.aimX = aimX;
            entry.aimY = aimY;
            entry.target = target;
            entry.onCreated = onCreated;
            bulletCount++;
        }

        void clear(){
            actions.clear();
            effectCount = 0;
            bulletCount = 0;
            soundCount = 0;
        }

        void flush(){
            var bulItems = bullets.items;
            for(int i = 0; i < bulletCount; i++){
                BulletEntry b = bulItems[i];
                Bullet spawned = b.type.create(b.owner, b.shooter, b.team, b.x, b.y, b.angle, b.damage, b.velocityScl, b.lifetimeScl, b.data, b.mover, b.aimX, b.aimY, b.target);
                if(b.onCreated != null) b.onCreated.get(spawned);
                b.type = null;
                b.owner = null;
                b.shooter = null;
                b.team = null;
                b.data = null;
                b.mover = null;
                b.target = null;
                b.onCreated = null;
            }
            bulletCount = 0;

            var fxItems = effects.items;
            for(int i = 0; i < effectCount; i++){
                EffectEntry e = fxItems[i];
                flushColor.set(e.color);
                e.effect.create(e.x, e.y, e.rotation, flushColor, e.data);
                e.effect = null;
                e.data = null;
            }
            effectCount = 0;

            var sndItems = sounds.items;
            for(int i = 0; i < soundCount; i++){
                SoundEntry s = sndItems[i];
                if(s.hasPitchVol){
                    s.sound.at(s.x, s.y, s.pitch, s.volume);
                }else{
                    s.sound.at(s.x, s.y);
                }
                s.sound = null;
            }
            soundCount = 0;

            var actItems = actions.items;
            int size = actions.size;
            for(int i = 0; i < size; i++){
                actItems[i].run();
                actItems[i] = null;
            }
            actions.size = 0;
        }
    }
}
