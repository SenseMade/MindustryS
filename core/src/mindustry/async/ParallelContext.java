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

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Shared worker pool, thread-local scratch buffers, and deterministic deferred side-effect buffers
 * for running Mindustry logic-frame passes across multiple CPU cores.
 */
public final class ParallelContext{
    private static final AtomicInteger threadSeq = new AtomicInteger();

    private static final ExecutorService pool = Executors.newFixedThreadPool(MultiCoreConfig.workerThreads, r -> {
        Thread t = new Thread(r, "Mindustry-Worker-" + threadSeq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    private static final ThreadLocal<Scratch> localScratch = ThreadLocal.withInitial(Scratch::new);
    private static final ThreadLocal<SideEffectBuffer> activeBuffer = new ThreadLocal<>();

    private static final int maxWorkers = MultiCoreConfig.workerThreads + 1;
    private static final SideEffectBuffer[] sliceBuffers = new SideEffectBuffer[maxWorkers * 4];

    static{
        for(int i = 0; i < sliceBuffers.length; i++){
            sliceBuffers[i] = new SideEffectBuffer();
        }
    }

    private ParallelContext(){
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
            buf.actions.add(() -> sound.at(x, y));
        }else{
            sound.at(x, y);
        }
    }

    /** Plays a positional sound with pitch and volume now, or defers it if inside a parallel pass. */
    public static void playSound(Sound sound, float x, float y, float pitch, float volume){
        SideEffectBuffer buf = activeBuffer.get();
        if(buf != null){
            buf.actions.add(() -> sound.at(x, y, pitch, volume));
        }else{
            sound.at(x, y, pitch, volume);
        }
    }

    /** Runs a single Runnable concurrently with the calling thread running the second task. */
    public static void runDual(Runnable first, Runnable second){
        Future<?> future = pool.submit(second);
        Throwable mainErr = null;
        try{
            first.run();
        }catch(Throwable t){
            mainErr = t;
        }
        try{
            future.get();
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }catch(ExecutionException e){
            if(mainErr == null) mainErr = e.getCause();
        }
        if(mainErr != null){
            throw mainErr instanceof RuntimeException re ? re : new RuntimeException(mainErr);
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

        int maxSlices = Math.min(MultiCoreConfig.workerThreads + 1, Math.max(1, totalCount / Math.max(1, minPerSlice)));
        if(maxSlices <= 1){
            task.run(0, 0, totalCount);
            return;
        }

        int sliceCount = Math.min(maxSlices, sliceBuffers.length);
        int baseChunk = totalCount / sliceCount;
        int remainder = totalCount % sliceCount;

        CountDownLatch latch = new CountDownLatch(sliceCount - 1);
        AtomicReference<Throwable> error = new AtomicReference<>();

        int cursor = baseChunk + (remainder > 0 ? 1 : 0);
        int slice0End = cursor;

        for(int s = 1; s < sliceCount; s++){
            final int sliceIndex = s;
            final int start = cursor;
            final int len = baseChunk + (s < remainder ? 1 : 0);
            final int end = start + len;
            cursor = end;

            pool.execute(() -> {
                SideEffectBuffer buf = useBuffers ? sliceBuffers[sliceIndex] : null;
                if(buf != null){
                    buf.clear();
                    activeBuffer.set(buf);
                }
                try{
                    task.run(sliceIndex, start, end);
                }catch(Throwable t){
                    error.compareAndSet(null, t);
                }finally{
                    if(buf != null){
                        activeBuffer.remove();
                    }
                    latch.countDown();
                }
            });
        }

        SideEffectBuffer buf0 = useBuffers ? sliceBuffers[0] : null;
        if(buf0 != null){
            buf0.clear();
            activeBuffer.set(buf0);
        }
        try{
            task.run(0, 0, slice0End);
        }catch(Throwable t){
            error.compareAndSet(null, t);
        }finally{
            if(buf0 != null){
                activeBuffer.remove();
            }
        }

        try{
            latch.await();
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }

        Throwable err = error.get();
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

        // Cap active threads so tiny chunk counts don't over-subscribe wakeups
        int sliceCount = Math.min(Math.min(taskCount, Math.max(2, Math.min(MultiCoreConfig.workerThreads + 1, (taskCount + 1) / 2))), sliceBuffers.length);
        AtomicInteger nextTask = new AtomicInteger(0);
        CountDownLatch latch = new CountDownLatch(sliceCount - 1);
        AtomicReference<Throwable> error = new AtomicReference<>();

        for(int s = 1; s < sliceCount; s++){
            final int sliceIndex = s;
            pool.execute(() -> {
                SideEffectBuffer buf = useBuffers ? sliceBuffers[sliceIndex] : null;
                if(buf != null){
                    buf.clear();
                    activeBuffer.set(buf);
                }
                try{
                    int idx;
                    while((idx = nextTask.getAndIncrement()) < taskCount){
                        task.run(idx);
                    }
                }catch(Throwable t){
                    error.compareAndSet(null, t);
                }finally{
                    if(buf != null){
                        activeBuffer.remove();
                    }
                    latch.countDown();
                }
            });
        }

        SideEffectBuffer buf0 = useBuffers ? sliceBuffers[0] : null;
        if(buf0 != null){
            buf0.clear();
            activeBuffer.set(buf0);
        }
        try{
            int idx;
            while((idx = nextTask.getAndIncrement()) < taskCount){
                task.run(idx);
            }
        }catch(Throwable t){
            error.compareAndSet(null, t);
        }finally{
            if(buf0 != null){
                activeBuffer.remove();
            }
        }

        try{
            latch.await();
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }

        Throwable err = error.get();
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

    private static final class SideEffectBuffer{
        final Seq<Runnable> actions = new Seq<>(false, 64, Runnable.class);
        final Seq<EffectEntry> effects = new Seq<>(false, 64, EffectEntry.class);
        final Seq<BulletEntry> bullets = new Seq<>(false, 64, BulletEntry.class);
        int effectCount = 0, bulletCount = 0;
        final Color flushColor = new Color();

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
