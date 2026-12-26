package mindustry.ui.sidebar;

import arc.func.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;

/**
 * Incremental ID-keyed reconciler with synchronized FLIP slide animations and scroll-anchor compensation.
 *
 * <ul>
 *   <li>Appends new rows directly without clearing existing rows.</li>
 *   <li>Updates mutated rows in-place inside their stable {@link FlipSlotTable} container.</li>
 *   <li>On reorder or top fade-out, animates all displaced rows over the exact same duration
 *       ({@link #FLIP_DURATION_SEC}) so passive chat glides calmly while an actively moving
 *       notification slides smoothly to the bottom <b>behind</b> passive rows ({@link FlipFeedTable}).</li>
 *   <li>Computes {@link ReconcileResult#movedAboveHeight} so scrolled-up views can compensate
 *       {@code scrollY} synchronously with zero text jump.</li>
 * </ul>
 */
public final class ChatFeedReconciler{
    public static final float FLIP_DURATION_SEC = 0.22f;
    public static final float MAX_FLIP_TRAVEL_DP = 160f;

    /**
     * Per-row wrapper table supporting synchronized vertical FLIP offsets via Arc's native
     * {@link Element#translation} without interfering with {@link Table#layout()}.
     */
    public static final class FlipSlotTable extends Table{
        float flipStartOffsetY = 0f;
        float flipOffsetY = 0f;
        float flipElapsed = 0f;
        boolean flipActive = false;
        boolean activeMover = false;

        public FlipSlotTable(){
            left();
        }

        public boolean isFlipActive(){
            return flipActive;
        }

        public boolean isActiveMover(){
            return flipActive && activeMover;
        }

        public float currentFlipOffsetY(){
            return flipActive ? flipOffsetY : 0f;
        }

        public void startFlip(float offsetY, boolean activeMover){
            if(Math.abs(offsetY) < 0.75f){
                cancelFlip();
                return;
            }
            this.flipStartOffsetY = offsetY;
            this.flipOffsetY = offsetY;
            this.flipElapsed = 0f;
            this.flipActive = true;
            this.activeMover = activeMover;
            this.translation.y = offsetY;
        }

        public void cancelFlip(){
            this.flipStartOffsetY = 0f;
            this.flipOffsetY = 0f;
            this.flipElapsed = 0f;
            this.flipActive = false;
            this.activeMover = false;
            this.translation.y = 0f;
        }

        @Override
        public void act(float delta){
            super.act(delta);
            if(flipActive){
                float dt = Time.delta > 0f ? (Time.delta / 60f) : delta;
                flipElapsed += dt;
                float t = Mathf.clamp(flipElapsed / FLIP_DURATION_SEC);
                if(t >= 1f){
                    cancelFlip();
                }else{
                    float ease = Interp.pow3Out.apply(t);
                    flipOffsetY = flipStartOffsetY * (1f - ease);
                    translation.y = flipOffsetY;
                }
            }
        }
    }

    /**
     * Feed container table that draws actively-moving-to-bottom notifications <b>behind</b>
     * passive chat rows during a FLIP transition so moving cards never obscure text being read.
     * Falls back directly to {@code super.drawChildren()} with zero overhead when idle.
     */
    public static class FlipFeedTable extends Table{
        private boolean[] savedVisible = {};

        @Override
        protected void drawChildren(){
            SnapshotSeq<Element> kids = getChildren();
            int count = kids.size;
            boolean hasActiveMover = false;
            for(int i = 0; i < count; i++){
                if(kids.get(i) instanceof FlipSlotTable fs && fs.isActiveMover()){
                    hasActiveMover = true;
                    break;
                }
            }
            if(!hasActiveMover){
                super.drawChildren();
                return;
            }

            if(savedVisible.length < count){
                savedVisible = new boolean[Math.max(count, 16)];
            }
            for(int i = 0; i < count; i++){
                savedVisible[i] = kids.get(i).visible;
            }
            try{
                // Pass 1: draw actively-moving notifications in the back
                for(int i = 0; i < count; i++){
                    Element child = kids.get(i);
                    boolean isMover = child instanceof FlipSlotTable fs && fs.isActiveMover();
                    child.visible = savedVisible[i] && isMover;
                }
                super.drawChildren();

                // Pass 2: draw passive chat & stationary rows in front
                for(int i = 0; i < count; i++){
                    Element child = kids.get(i);
                    boolean isMover = child instanceof FlipSlotTable fs && fs.isActiveMover();
                    child.visible = savedVisible[i] && !isMover;
                }
                super.drawChildren();
            }finally{
                for(int i = 0; i < count; i++){
                    kids.get(i).visible = savedVisible[i];
                }
            }
        }
    }

    public static final class RowSpec{
        public final String key;
        public final String fingerprint;
        public final float width;
        public final float padBottom;
        public final Cons<Table> populator;

        public RowSpec(String key, String fingerprint, float width, float padBottom, Cons<Table> populator){
            this.key = key;
            this.fingerprint = fingerprint;
            this.width = width;
            this.padBottom = padBottom;
            this.populator = populator;
        }
    }

    private static final class Slot{
        final String key;
        String fingerprint;
        final FlipSlotTable container;
        float width;
        float padBottom;
        int lastIndex;
        float capturedPos;
        float capturedTopDist;
        float capturedHeight;

        Slot(String key, String fingerprint, float width, float padBottom){
            this.key = key;
            this.fingerprint = fingerprint;
            this.width = width;
            this.padBottom = padBottom;
            this.container = new FlipSlotTable();
        }
    }

    public static final class ReconcileResult{
        public int appended;
        public int updated;
        public int removed;
        public int movedToBottom;
        public float movedAboveHeight;
        public boolean fullRebuild;
    }

    private final Seq<Slot> slots = new Seq<>();
    private final ObjectMap<String, Slot> slotByKey = new ObjectMap<>();

    private int totalFullRebuilds = 0;
    private int totalAppends = 0;
    private int totalInPlaceUpdates = 0;
    private int totalRemovals = 0;

    public int slotCount(){ return slots.size; }
    public int totalFullRebuilds(){ return totalFullRebuilds; }
    public int totalAppends(){ return totalAppends; }
    public int totalInPlaceUpdates(){ return totalInPlaceUpdates; }
    public int totalRemovals(){ return totalRemovals; }

    public void cancelAnimations(){
        for(int i = 0; i < slots.size; i++){
            slots.get(i).container.cancelFlip();
        }
    }

    public void clear(Table list){
        cancelAnimations();
        slots.clear();
        slotByKey.clear();
        if(list != null) list.clearChildren();
    }

    public ReconcileResult reconcile(Table list, Seq<RowSpec> specs){
        return reconcile(list, specs, false, false, -1f, null);
    }

    public ReconcileResult reconcile(Table list, Seq<RowSpec> specs, boolean animateFlip, boolean topAnchored, float scrollYForCompensate){
        return reconcile(list, specs, animateFlip, topAnchored, scrollYForCompensate, null);
    }

    /**
     * Reconciles {@code specs} into {@code list}.
     *
     * @param animateFlip          when {@code true}, surviving rows displaced by a reorder or removal
     *                             glide smoothly over {@link #FLIP_DURATION_SEC}.
     * @param topAnchored          {@code true} for top-anchored containers (e.g. Collapsed HUD or a short
     *                             {@code ScrollPane} list) where visual Y is measured from the top edge;
     *                             {@code false} for bottom-anchored scrollable content.
     * @param scrollYForCompensate when {@code >= 0} (scrolled-up {@code ScrollPane}), accumulates the height of
     *                             any row that moved from strictly above {@code scrollYForCompensate} downward
     *                             so the caller can adjust {@code scrollY} synchronously with zero text jump.
     * @param relayout             optional container relayout callback (e.g. {@code scrollPane::layout}) so a
     *                             {@code ScrollPane} child keeps its viewport-stretched height instead of
     *                             being shrunk by {@link Table#pack()}.
     */
    public ReconcileResult reconcile(
        Table list,
        Seq<RowSpec> specs,
        boolean animateFlip,
        boolean topAnchored,
        float scrollYForCompensate,
        @Nullable Runnable relayout
    ){
        ReconcileResult res = new ReconcileResult();
        if(list == null) return res;

        // Fast-path 1: existing prefix matches key-for-key (in-place updates + optional pure tail appends)
        boolean prefixMatches = specs.size >= slots.size;
        if(prefixMatches){
            for(int i = 0; i < slots.size; i++){
                if(!slots.get(i).key.equals(specs.get(i).key)){
                    prefixMatches = false;
                    break;
                }
            }
        }

        if(prefixMatches){
            for(int i = 0; i < slots.size; i++){
                Slot slot = slots.get(i);
                RowSpec spec = specs.get(i);
                if(!slot.fingerprint.equals(spec.fingerprint)){
                    slot.fingerprint = spec.fingerprint;
                    slot.container.clearChildren();
                    spec.populator.get(slot.container);
                    res.updated++;
                    totalInPlaceUpdates++;
                }
            }
            for(int i = slots.size; i < specs.size; i++){
                RowSpec spec = specs.get(i);
                Slot slot = new Slot(spec.key, spec.fingerprint, spec.width, spec.padBottom);
                spec.populator.get(slot.container);
                slots.add(slot);
                slotByKey.put(slot.key, slot);
                list.add(slot.container).width(spec.width).left().padBottom(spec.padBottom).row();
                res.appended++;
                totalAppends++;
            }
            return res;
        }

        // Capture old visual geometry BEFORE mutating list cells (enables smooth FLIP + scroll compensation).
        float oldListH = list.getHeight();
        boolean hasLaidOutGeometry = oldListH > 1f;
        for(int i = 0; i < slots.size; i++){
            Slot s = slots.get(i);
            s.lastIndex = i;
            float visY = s.container.y + s.container.currentFlipOffsetY();
            s.capturedHeight = s.container.getHeight();
            s.capturedTopDist = oldListH - (visY + s.capturedHeight);
            s.capturedPos = topAnchored ? (visY - oldListH) : visY;
        }

        // General path: reuse surviving slot containers intact (zero widget recreation for unchanged rows!),
        // only populate new/mutated containers, and re-attach cached containers in the new order.
        Seq<Slot> nextSlots = new Seq<>(specs.size);
        ObjectSet<String> keepKeys = new ObjectSet<>(specs.size * 2);
        for(int i = 0; i < specs.size; i++){
            keepKeys.add(specs.get(i).key);
        }

        for(int i = 0; i < slots.size; i++){
            if(!keepKeys.contains(slots.get(i).key)){
                res.removed++;
                totalRemovals++;
            }
        }

        for(int i = 0; i < specs.size; i++){
            RowSpec spec = specs.get(i);
            Slot existing = slotByKey.get(spec.key);
            if(existing != null){
                existing.width = spec.width;
                existing.padBottom = spec.padBottom;
                if(!existing.fingerprint.equals(spec.fingerprint)){
                    existing.fingerprint = spec.fingerprint;
                    existing.container.clearChildren();
                    spec.populator.get(existing.container);
                    res.updated++;
                    totalInPlaceUpdates++;
                }
                if(i > existing.lastIndex && i == specs.size - 1){
                    res.movedToBottom++;
                }
                nextSlots.add(existing);
            }else{
                Slot created = new Slot(spec.key, spec.fingerprint, spec.width, spec.padBottom);
                created.lastIndex = -1;
                spec.populator.get(created.container);
                nextSlots.add(created);
                res.appended++;
                totalAppends++;
            }
        }

        slots.clear();
        slotByKey.clear();
        list.clearChildren();
        for(int i = 0; i < nextSlots.size; i++){
            Slot s = nextSlots.get(i);
            slots.add(s);
            slotByKey.put(s.key, s);
            list.add(s.container).width(s.width).left().padBottom(s.padBottom).row();
        }
        res.fullRebuild = true;
        totalFullRebuilds++;

        if(hasLaidOutGeometry && (animateFlip || scrollYForCompensate >= 0f)){
            if(relayout != null){
                list.invalidate();
                relayout.run();
                list.layout();
            }else{
                list.pack();
                list.layout();
            }
            float newListH = list.getHeight();
            float maxFlipPx = Scl.scl(MAX_FLIP_TRAVEL_DP);

            // Pass 1: compute total height of rows that moved from strictly above the scroll viewport to below it.
            if(scrollYForCompensate >= 0f){
                for(int i = 0; i < slots.size; i++){
                    Slot s = slots.get(i);
                    if(s.lastIndex < 0 || i <= s.lastIndex) continue;
                    float newTopDist = newListH - (s.container.y + s.container.getHeight());
                    if((s.capturedTopDist + s.capturedHeight) <= scrollYForCompensate + 1f && newTopDist > scrollYForCompensate){
                        res.movedAboveHeight += s.capturedHeight + Scl.scl(s.padBottom);
                    }
                }
            }

            // Pass 2: start synchronized FLIP animations (passive rows glide up in front; active movers glide down behind).
            for(int i = 0; i < slots.size; i++){
                Slot s = slots.get(i);
                if(s.lastIndex < 0) continue; // newly added row

                float newY = s.container.y;
                float newTopDist = newListH - (newY + s.container.getHeight());
                boolean movedDown = i > s.lastIndex;

                if(scrollYForCompensate >= 0f && movedDown
                    && (s.capturedTopDist + s.capturedHeight) <= scrollYForCompensate + 1f
                    && newTopDist > scrollYForCompensate){
                    s.container.cancelFlip();
                    continue;
                }

                if(!animateFlip){
                    s.container.cancelFlip();
                    continue;
                }

                float newPos = topAnchored ? (newY - newListH) : newY;
                float deltaY = s.capturedPos - newPos;

                // When scrolled up reading history, rows staying stationary relative to scrollY (after compensation)
                // stay pixel-locked instead of animating.
                if(scrollYForCompensate >= 0f && !movedDown){
                    float compensatedDelta = (s.capturedTopDist - res.movedAboveHeight) - newTopDist;
                    if(Math.abs(compensatedDelta) < 1.5f){
                        s.container.cancelFlip();
                        continue;
                    }
                    deltaY = -compensatedDelta;
                }

                if(Math.abs(deltaY) < 0.75f){
                    s.container.cancelFlip();
                    continue;
                }

                float clamped = Mathf.clamp(deltaY, -maxFlipPx, maxFlipPx);
                boolean isActiveMover = movedDown && clamped > 0f;
                s.container.startFlip(clamped, isActiveMover);
            }
        }

        return res;
    }
}
