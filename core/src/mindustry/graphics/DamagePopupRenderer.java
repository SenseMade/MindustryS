package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.ui.*;

import java.util.concurrent.atomic.*;

/**
 * Multi-core thread-safe, zero-allocation floating damage and heal popup renderer.
 * Worker threads record hits into a bounded lock-free ring buffer; the main thread
 * drains, spatially aggregates nearby hits within a 15-tick window, and renders them.
 */
public final class DamagePopupRenderer{
    public static final int MAX_ACTIVE = 256;
    private static final int RING_CAPACITY = 512;
    private static final int RING_MASK = RING_CAPACITY - 1;
    private static final float MERGE_WINDOW_TICKS = 15f;
    private static final float MERGE_RADIUS2 = 18f * 18f;
    private static final float LIFETIME_TICKS = 48f;

    private static final PendingHit[] ring = new PendingHit[RING_CAPACITY];
    private static final AtomicInteger writeSeq = new AtomicInteger(0);
    private static volatile int readSeq = 0;

    private static final PopupEntry[] active = new PopupEntry[MAX_ACTIVE];
    private static int activeCount = 0;
    private static final Rect viewBounds = new Rect();

    static{
        for(int i = 0; i < RING_CAPACITY; i++){
            ring[i] = new PendingHit();
        }
        for(int i = 0; i < MAX_ACTIVE; i++){
            active[i] = new PopupEntry();
        }
    }

    private DamagePopupRenderer(){
    }

    /**
     * Thread-safe recording helper resolving {@link Team} from an arbitrary entity object.
     */
    public static void recordEntity(float x, float y, float amount, boolean heal, @Nullable Object entity){
        record(x, y, amount, heal, entity instanceof Teamc tc ? tc.team() : null);
    }

    /**
     * Thread-safe recording hook callable from main thread or Multi-Core worker threads.
     */
    public static void record(float x, float y, float amount, boolean heal, @Nullable Team team){
        if(Vars.headless || !ForkQoL.damagePopup || amount < ForkQoL.damagePopupMin) return;

        // Reserve sequence via CAS only when space is available so a full ring never skips a
        // sequence number and permanently stalls drainPending().
        int seq;
        while(true){
            seq = writeSeq.get();
            if(seq - readSeq >= RING_CAPACITY){
                return;
            }
            if(writeSeq.compareAndSet(seq, seq + 1)){
                break;
            }
        }

        PendingHit slot = ring[seq & RING_MASK];
        slot.x = x;
        slot.y = y;
        slot.amount = amount;
        slot.heal = heal;
        slot.team = team;
        slot.publishedSeq.set(seq);
    }

    /**
     * Drains pending queued hits into the active popup pool with spatial-temporal aggregation.
     * Must be called from the main thread only.
     */
    public static void drainPending(){
        while(true){
            int r = readSeq;
            PendingHit slot = ring[r & RING_MASK];
            if(slot.publishedSeq.get() != r){
                break;
            }
            addOrMerge(slot.x, slot.y, slot.amount, slot.heal, slot.team);
            slot.team = null;
            readSeq = r + 1;
        }
    }

    private static void addOrMerge(float x, float y, float amount, boolean heal, @Nullable Team team){
        for(int i = 0; i < activeCount; i++){
            PopupEntry e = active[i];
            if(e.heal == heal && e.age <= MERGE_WINDOW_TICKS && Mathf.dst2(e.x, e.y, x, y) <= MERGE_RADIUS2){
                e.amount += amount;
                e.age = 0f;
                e.refreshText();
                return;
            }
        }

        PopupEntry target;
        if(activeCount < MAX_ACTIVE){
            target = active[activeCount++];
        }else{
            int oldestIdx = 0;
            float maxAge = active[0].age;
            for(int i = 1; i < activeCount; i++){
                if(active[i].age > maxAge){
                    maxAge = active[i].age;
                    oldestIdx = i;
                }
            }
            target = active[oldestIdx];
        }

        target.x = x;
        target.y = y;
        target.amount = amount;
        target.heal = heal;
        target.team = team;
        target.age = 0f;
        target.refreshText();
    }

    public static void draw(){
        if(Vars.headless || !ForkQoL.damagePopup) return;
        drainPending();
        if(activeCount == 0) return;

        boolean paused = Vars.state == null || Vars.state.isPaused();
        boolean hasCamera = Core.camera != null;
        if(hasCamera){
            Core.camera.bounds(viewBounds).grow(32f);
        }
        Font font = Fonts.outline;
        float prevScaleX = 1f, prevScaleY = 1f;
        boolean prevInt = false;
        if(font != null){
            prevInt = font.usesIntegerPositions();
            prevScaleX = font.getData().scaleX;
            prevScaleY = font.getData().scaleY;
            font.setUseIntegerPositions(false);
        }

        for(int i = 0; i < activeCount; ){
            PopupEntry e = active[i];
            if(!paused){
                e.age += Time.delta;
            }
            if(e.age >= LIFETIME_TICKS){
                int last = activeCount - 1;
                if(i != last){
                    PopupEntry tmp = active[i];
                    active[i] = active[last];
                    active[last] = tmp;
                }
                active[last].team = null;
                active[last].cachedText = null;
                activeCount = last;
                continue;
            }

            if(font != null){
                float rise = e.age * 0.35f;
                float drawY = e.y + 8f + rise;
                if(!hasCamera || viewBounds.contains(e.x, drawY)){
                    float frac = e.age / LIFETIME_TICKS;
                    float alpha = frac < 0.7f ? 1f : Mathf.clamp(1f - (frac - 0.7f) / 0.3f);
                    float scale = 0.24f + Math.min(0.14f, e.amount / 2500f);

                    Color c = e.heal ? Pal.heal : (e.amount >= 500f ? Pal.accent : Color.scarlet);
                    font.getData().setScale(scale);
                    font.setColor(c.r, c.g, c.b, alpha);
                    String txt = e.cachedText != null ? e.cachedText : formatPopup(e.amount, e.heal);
                    font.draw(txt, e.x, drawY, 0f, Align.center, false);
                }
            }

            i++;
        }

        if(font != null){
            font.getData().setScale(prevScaleX, prevScaleY);
            font.setUseIntegerPositions(prevInt);
            font.setColor(Color.white);
        }
        Draw.reset();
    }

    public static void clear(){
        activeCount = 0;
        writeSeq.set(0);
        readSeq = 0;
        for(int i = 0; i < RING_CAPACITY; i++){
            ring[i].publishedSeq.set(-1);
            ring[i].team = null;
        }
        for(int i = 0; i < MAX_ACTIVE; i++){
            active[i].team = null;
            active[i].cachedText = null;
        }
    }

    public static int activeCount(){
        return activeCount;
    }

    public static float activeAmount(int index){
        return active[index].amount;
    }

    public static boolean activeIsHeal(int index){
        return active[index].heal;
    }

    public static @Nullable String activeText(int index){
        return active[index].cachedText;
    }

    private static String formatPopup(float amount, boolean heal){
        String prefix = heal ? "+" : "-";
        if(amount >= 1000f){
            return prefix + Strings.autoFixed(amount / 1000f, 1) + "k";
        }
        return prefix + Math.round(amount);
    }

    private static final class PendingHit{
        final AtomicInteger publishedSeq = new AtomicInteger(-1);
        float x, y, amount;
        boolean heal;
        @Nullable Team team;
    }

    private static final class PopupEntry{
        float x, y, amount, age;
        boolean heal;
        @Nullable Team team;
        @Nullable String cachedText;

        void refreshText(){
            cachedText = formatPopup(amount, heal);
        }
    }
}
