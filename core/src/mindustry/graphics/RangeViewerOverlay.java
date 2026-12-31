package mindustry.graphics;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.core.GameState.*;
import mindustry.entities.*;
import mindustry.entities.bullet.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.input.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.*;
import mindustry.world.blocks.defense.turrets.*;

/**
 * Cursor-centered Range Viewer overlay:
 * <ul>
 *   <li>Tap {@link Binding#rangeViewer} to toggle ON/OFF.</li>
 *   <li>Hold {@link Binding#rangeViewer} + scroll wheel to resize the mouse probe circle (spins the probe's
 *       dashed indicator while held; if resized while already ON, releasing keeps the viewer ON).</li>
 *   <li>Queries all combat turrets (including off-screen long-range turrets) and weaponed units whose range
 *       reaches any point inside the probe circle, drawing their range rings and dashed pointer lines
 *       starting from the probe circle's edge, colored by each threat's {@link Team#color}.</li>
 * </ul>
 */
public final class RangeViewerOverlay{
    public static final String SETTINGS_RADIUS_KEY = "qol.rangeviewer.radius";
    public static final float DEFAULT_RADIUS_TILES = 6f;
    public static final float MIN_RADIUS_TILES = 0f;
    public static final float MAX_RADIUS_TILES = 40f;
    public static final float SPIN_DEG_PER_SEC = 40f;

    /**
     * Pure stateful controller for hold/tap/scroll-resize behavior and dashed-ring spin angle.
     * Kept free of static graphics/Core dependencies so it is directly unit-testable.
     */
    public static final class Controller{
        private boolean active = false;
        private boolean holding = false;
        private boolean wasActiveAtPress = false;
        private boolean resizedDuringHold = false;
        private float probeRadiusTiles = DEFAULT_RADIUS_TILES;
        private float dashSpinDeg = 0f;

        public boolean isActive(){ return active; }
        public boolean isHolding(){ return holding; }
        public boolean wasResizedDuringHold(){ return resizedDuringHold; }
        public float probeRadiusTiles(){ return probeRadiusTiles; }
        public float probeRadiusWorld(){ return probeRadiusTiles * Vars.tilesize; }
        public float dashSpinDeg(){ return dashSpinDeg; }

        public void setProbeRadiusTiles(float tiles){
            probeRadiusTiles = clampRadiusTiles(tiles);
        }

        public void resetOnMenuExit(){
            active = false;
            holding = false;
            wasActiveAtPress = false;
            resizedDuringHold = false;
        }

        public void cancelHold(){
            holding = false;
            wasActiveAtPress = false;
            resizedDuringHold = false;
        }

        /**
         * Advances the key-hold/tap/resize state machine by one frame.
         *
         * @return {@code true} if {@link #probeRadiusTiles} changed this frame (caller should persist to settings).
         */
        public boolean update(boolean keyDown, float scrollDelta, float dtSec, boolean inputBlocked){
            if(inputBlocked){
                if(holding){
                    cancelHold();
                }
                return false;
            }

            boolean radiusChanged = false;
            if(keyDown){
                if(!holding){
                    holding = true;
                    wasActiveAtPress = active;
                    resizedDuringHold = false;
                    active = true;
                }

                if(dtSec > 0f){
                    dashSpinDeg = (dashSpinDeg + dtSec * SPIN_DEG_PER_SEC) % 360f;
                }

                if(Math.abs(scrollDelta) > 0.001f){
                    resizedDuringHold = true;
                    float next = stepRadiusTiles(probeRadiusTiles, scrollDelta > 0f ? 1 : -1);
                    if(Math.abs(next - probeRadiusTiles) > 0.001f){
                        probeRadiusTiles = next;
                        radiusChanged = true;
                    }
                }
            }else if(holding){
                holding = false;
                if(wasActiveAtPress && !resizedDuringHold){
                    active = false;
                }
                wasActiveAtPress = false;
                resizedDuringHold = false;
            }
            return radiusChanged;
        }
    }

    private static final class ThreatHit{
        float x, y, range, minRange, bodyRadius;
        Team team = Team.sharded;
        Color color = Color.white;
        String name = "";
        boolean isUnit;
        boolean offscreen;
        boolean hasLabel;
        float labelX, labelY;
        int cachedTilesAway = -1;
        String cachedTagName = "";
        String cachedTag = "";
    }

    /** Analytical circular arc belonging to the combined outer union boundary of a team's ranges. */
    public static final class UnionArc{
        public float cx, cy, radius, startRad, endRad;

        public UnionArc(){
        }

        public UnionArc(float cx, float cy, float radius, float startRad, float endRad){
            this.cx = cx;
            this.cy = cy;
            this.radius = radius;
            this.startRad = startRad;
            this.endRad = endRad;
        }

        public boolean isFullCircle(){
            return (endRad - startRad) >= Mathf.PI2 - 1e-3f;
        }
    }

    private static final Controller controller = new Controller();
    private static final Seq<ThreatHit> hitPool = new Seq<>(32);
    private static int hitCount = 0;

    // Reusable zero-allocation scratch buffers for per-team union boundary computation
    private static final Seq<Team> teamOrder = new Seq<>(8);
    private static final IntSeq teamHitIndices = new IntSeq(32);
    private static final FloatSeq circleScratch = new FloatSeq(96);
    private static final FloatSeq blockedScratch = new FloatSeq(64);
    private static final FloatSeq mergedScratch = new FloatSeq(64);
    private static final Seq<UnionArc> unionArcPool = new Seq<>(64);
    private static int unionArcCount = 0;

    private static final float ZONE_TINT_ALPHA = 0.095f;
    private static final float UNION_EPS = 1e-4f;

    private static final Rect camBounds = new Rect();
    private static final Vec2 clipOut = new Vec2();

    private static boolean eventsRegistered = false;
    private static float cachedMaxTurretRange = -1f;
    private static float cachedMaxUnitRange = -1f;

    // Frame-local query parameters for allocation-free quadtree callbacks
    private static float qMx, qMy, qProbeR;
    private static Team qViewerTeam = Team.sharded;
    private static boolean qUseFog;

    private static final Cons<Building> turretQueryConsumer = b -> {
        if(!isCombatTurret(b)) return;
        BaseTurret.BaseTurretBuild tb = (BaseTurret.BaseTurretBuild)b;
        if(qUseFog && tb.inFogTo(qViewerTeam)) return;
        float range = tb.range();
        float minRange = tb.block instanceof Turret tur ? tur.minRange : 0f;
        if(!canHitProbeCircle(tb.x, tb.y, range, minRange, qMx, qMy, qProbeR)) return;
        recordHit(
            tb.x, tb.y, range, minRange,
            tb.block.size * Vars.tilesize * 0.5f,
            tb.team,
            tb.team.color,
            tb.block.localizedName,
            false
        );
    };

    private static final Cons<Unit> unitQueryConsumer = u -> {
        if(u == null || !u.isValid() || !u.hasWeapons()) return;
        if(qUseFog && u.inFogTo(qViewerTeam)) return;
        float range = u.range();
        if(!canHitProbeCircle(u.x, u.y, range, 0f, qMx, qMy, qProbeR)) return;
        recordHit(
            u.x, u.y, range, 0f,
            Math.max(4f, u.hitSize * 0.55f),
            u.team,
            u.team.color,
            u.type != null ? u.type.localizedName : "Unit",
            true
        );
    };

    private RangeViewerOverlay(){
    }

    public static void ensureRegistered(){
        if(eventsRegistered) return;
        eventsRegistered = true;
        Events.on(StateChangeEvent.class, e -> {
            if(e.to == State.menu){
                controller.resetOnMenuExit();
            }
        });
        Events.on(WorldLoadEvent.class, e -> {
            controller.cancelHold();
            cachedMaxTurretRange = -1f;
            cachedMaxUnitRange = -1f;
        });
    }

    public static void syncFromSettings(){
        if(Core.settings != null){
            controller.setProbeRadiusTiles(Core.settings.getFloat(SETTINGS_RADIUS_KEY, DEFAULT_RADIUS_TILES));
        }
    }

    public static boolean isActive(){
        return controller.isActive();
    }

    public static boolean isHolding(){
        return controller.isHolding();
    }

    public static boolean isConsumingScroll(){
        if(controller.isHolding()) return true;
        if(Vars.headless || Vars.state == null || !Vars.state.isGame() || Core.input == null || Core.scene == null) return false;
        if(Core.scene.hasDialog() || Core.scene.hasKeyboard() || Core.scene.hasField()) return false;
        return Core.input.keyDown(Binding.rangeViewer);
    }

    public static float probeRadiusTiles(){
        return controller.probeRadiusTiles();
    }

    /**
     * Polls {@link Binding#rangeViewer} and mouse wheel from {@link DesktopInput#update()}.
     * Must run BEFORE camera zoom and block rotation so scroll input is cleanly consumed while holding.
     */
    public static void updateFromInput(){
        ensureRegistered();
        if(Vars.headless || Core.input == null || Core.scene == null) return;

        boolean inGame = Vars.state != null && Vars.state.isGame();
        if(!inGame){
            controller.resetOnMenuExit();
            return;
        }

        boolean inputBlocked = Core.scene.hasDialog()
            || Core.scene.hasKeyboard()
            || Core.scene.hasField()
            || (Vars.ui != null && ((Vars.ui.chatfrag != null && Vars.ui.chatfrag.shown())
                || (Vars.ui.consolefrag != null && Vars.ui.consolefrag.shown())));

        boolean keyDown = !inputBlocked && Core.input.keyDown(Binding.rangeViewer);
        float scroll = keyDown ? Core.input.axisTap(Binding.zoom) : 0f;
        float dtSec = Time.delta / 60f;

        if(controller.update(keyDown, scroll, dtSec, inputBlocked) && Core.settings != null){
            Core.settings.put(SETTINGS_RADIUS_KEY, controller.probeRadiusTiles());
        }
    }

    // ---- Pure testable geometry & stepping helpers ----

    public static float clampRadiusTiles(float tiles){
        if(!Float.isFinite(tiles)) return DEFAULT_RADIUS_TILES;
        return Mathf.clamp(tiles, MIN_RADIUS_TILES, MAX_RADIUS_TILES);
    }

    public static float stepRadiusTiles(float currentTiles, int direction){
        if(direction == 0) return clampRadiusTiles(currentTiles);
        if(direction > 0){
            float step = currentTiles >= 12f ? 2f : 1f;
            return clampRadiusTiles(Mathf.round(currentTiles + step));
        }else{
            float step = currentTiles > 12f ? 2f : 1f;
            return clampRadiusTiles(Mathf.round(currentTiles - step));
        }
    }

    public static boolean isCombatTurret(@Nullable Building b){
        return b instanceof BaseTurret.BaseTurretBuild && !(b instanceof BuildTurret.BuildTurretBuild);
    }

    /**
     * Returns {@code true} iff a circular weapon with outer {@code range} and optional inner deadzone
     * {@code minRange} centered at {@code (tx, ty)} can hit at least one point inside the probe circle
     * centered at {@code (mx, my)} with radius {@code probeR}.
     */
    public static boolean canHitProbeCircle(float tx, float ty, float range, float minRange, float mx, float my, float probeR){
        if(range <= 0f) return false;
        float pr = Math.max(0f, probeR);
        float d = Mathf.dst(tx, ty, mx, my);
        if(d > range + pr) return false;
        if(minRange > 0f && d + pr < minRange) return false;
        return true;
    }

    /**
     * Computes the start point on the probe circle's outer edge along the ray from {@code (mx, my)}
     * toward {@code (tx, ty)}, falling back to {@code (mx, my)} when {@code probeR <= 0.5f} or when
     * the threat lies inside the probe circle.
     */
    public static Vec2 computeEdgeStartPoint(float mx, float my, float probeR, float tx, float ty, Vec2 out){
        float dx = tx - mx;
        float dy = ty - my;
        float dist = Mathf.len(dx, dy);
        if(probeR <= 0.5f || dist <= probeR || dist <= 0.001f){
            return out.set(mx, my);
        }
        float inv = probeR / dist;
        return out.set(mx + dx * inv, my + dy * inv);
    }

    /**
     * Clips the ray from {@code (x1, y1)} toward {@code (x2, y2)} against {@code bounds} shrunk by {@code pad}.
     */
    public static Vec2 clipRayToRect(float x1, float y1, float x2, float y2, Rect bounds, float pad, Vec2 out){
        float minX = bounds.x + pad;
        float maxX = bounds.x + bounds.width - pad;
        float minY = bounds.y + pad;
        float maxY = bounds.y + bounds.height - pad;
        float dx = x2 - x1;
        float dy = y2 - y1;
        float t = 1f;
        if(dx > 0.0001f) t = Math.min(t, (maxX - x1) / dx);
        else if(dx < -0.0001f) t = Math.min(t, (minX - x1) / dx);
        if(dy > 0.0001f) t = Math.min(t, (maxY - y1) / dy);
        else if(dy < -0.0001f) t = Math.min(t, (minY - y1) / dy);
        t = Mathf.clamp(t, 0f, 1f);
        return out.set(x1 + dx * t, y1 + dy * t);
    }

    private static void recordHit(float x, float y, float range, float minRange, float bodyRadius, @Nullable Team team, Color color, String name, boolean isUnit){
        ThreatHit hit;
        if(hitCount < hitPool.size){
            hit = hitPool.get(hitCount);
        }else{
            hit = new ThreatHit();
            hitPool.add(hit);
        }
        hit.x = x;
        hit.y = y;
        hit.range = range;
        hit.minRange = minRange;
        hit.bodyRadius = bodyRadius;
        hit.team = team != null ? team : Team.derelict;
        hit.color = color != null ? color : Color.white;
        hit.name = name != null ? name : "";
        hit.isUnit = isUnit;
        hitCount++;
    }

    /**
     * Pure analytical circle-union boundary solver.
     * Given packed circles {@code [cx0, cy0, r0, cx1, cy1, r1, ...]}, returns the exact outer boundary
     * {@link UnionArc}s (handling containment, identical stacked circles, and 0/2pi seam wrapping).
     */
    public static Seq<UnionArc> computeUnionArcs(float[] packedCircles, int circleCount){
        Seq<UnionArc> out = new Seq<>(Math.max(1, circleCount));
        if(packedCircles == null || circleCount <= 0) return out;
        circleScratch.clear();
        int len = Math.min(packedCircles.length, circleCount * 3);
        for(int i = 0; i < len; i++){
            circleScratch.add(packedCircles[i]);
        }
        int count = computeUnionArcsIntoPool(circleScratch);
        for(int i = 0; i < count; i++){
            UnionArc a = unionArcPool.get(i);
            out.add(new UnionArc(a.cx, a.cy, a.radius, a.startRad, a.endRad));
        }
        return out;
    }

    private static void addPoolArc(float cx, float cy, float radius, float startRad, float endRad){
        UnionArc a;
        if(unionArcCount < unionArcPool.size){
            a = unionArcPool.get(unionArcCount);
        }else{
            a = new UnionArc();
            unionArcPool.add(a);
        }
        a.cx = cx;
        a.cy = cy;
        a.radius = radius;
        a.startRad = startRad;
        a.endRad = endRad;
        unionArcCount++;
    }

    /** Zero-allocation circle-union outer boundary computation writing directly into {@link #unionArcPool}. */
    private static int computeUnionArcsIntoPool(FloatSeq packed){
        unionArcCount = 0;
        int n = packed.size / 3;
        if(n <= 0) return 0;

        float[] items = packed.items;
        for(int i = 0; i < n; i++){
            float cx = items[i * 3];
            float cy = items[i * 3 + 1];
            float ri = items[i * 3 + 2];
            if(ri <= UNION_EPS) continue;

            blockedScratch.clear();
            boolean fullyCovered = false;

            for(int j = 0; j < n; j++){
                if(i == j) continue;
                float ox = items[j * 3];
                float oy = items[j * 3 + 1];
                float rj = items[j * 3 + 2];
                if(rj <= UNION_EPS) continue;

                float dx = ox - cx;
                float dy = oy - cy;
                float d2 = dx * dx + dy * dy;
                float sumR = ri + rj;
                if(d2 >= (sumR - UNION_EPS) * (sumR - UNION_EPS)) continue;

                float d = (float)Math.sqrt(d2);
                if(d + ri <= rj + UNION_EPS){
                    // Identical stacked circle tie-breaker: keep lower index so boundary is still drawn once
                    if(d <= UNION_EPS && Math.abs(ri - rj) <= UNION_EPS && j > i){
                        continue;
                    }
                    fullyCovered = true;
                    break;
                }
                if(d + rj <= ri + UNION_EPS) continue;

                float base = (float)Math.atan2(dy, dx);
                float cosA = Mathf.clamp((ri * ri + d2 - rj * rj) / (2f * ri * d), -1f, 1f);
                float half = (float)Math.acos(cosA);

                float a0 = wrapAngleRad(base - half);
                float a1 = wrapAngleRad(base + half);
                if(a0 < a1){
                    blockedScratch.add(a0, a1);
                }else{
                    blockedScratch.add(a0, Mathf.PI2);
                    blockedScratch.add(0f, a1);
                }
            }

            if(fullyCovered) continue;

            if(blockedScratch.size == 0){
                addPoolArc(cx, cy, ri, 0f, Mathf.PI2);
                continue;
            }

            // Insertion-sort blocked interval pairs [start, end] by start angle (small K, zero allocation)
            int pairCount = blockedScratch.size / 2;
            float[] b = blockedScratch.items;
            for(int k = 1; k < pairCount; k++){
                float ks = b[k * 2];
                float ke = b[k * 2 + 1];
                int p = k - 1;
                while(p >= 0 && b[p * 2] > ks){
                    b[(p + 1) * 2] = b[p * 2];
                    b[(p + 1) * 2 + 1] = b[p * 2 + 1];
                    p--;
                }
                b[(p + 1) * 2] = ks;
                b[(p + 1) * 2 + 1] = ke;
            }

            // Merge overlapping blocked intervals
            mergedScratch.clear();
            float curS = b[0];
            float curE = b[1];
            for(int k = 1; k < pairCount; k++){
                float ns = b[k * 2];
                float ne = b[k * 2 + 1];
                if(ns <= curE + UNION_EPS){
                    if(ne > curE) curE = ne;
                }else{
                    mergedScratch.add(curS, curE);
                    curS = ns;
                    curE = ne;
                }
            }
            mergedScratch.add(curS, curE);

            // Complement intervals -> visible outer boundary arcs
            int firstArcIdx = unionArcCount;
            float cursor = 0f;
            float[] m = mergedScratch.items;
            int mPairs = mergedScratch.size / 2;
            for(int k = 0; k < mPairs; k++){
                float bs = m[k * 2];
                float be = m[k * 2 + 1];
                if(bs > cursor + UNION_EPS){
                    addPoolArc(cx, cy, ri, cursor, bs);
                }
                if(be > cursor) cursor = be;
            }
            if(cursor < Mathf.PI2 - UNION_EPS){
                addPoolArc(cx, cy, ri, cursor, Mathf.PI2);
            }

            // Stitch seam if visible arc wraps across angle 0 / 2pi
            if(unionArcCount - firstArcIdx >= 2){
                UnionArc first = unionArcPool.get(firstArcIdx);
                UnionArc last = unionArcPool.get(unionArcCount - 1);
                if(first.startRad <= UNION_EPS && last.endRad >= Mathf.PI2 - UNION_EPS){
                    first.startRad = last.startRad;
                    first.endRad = Mathf.PI2 + first.endRad;
                    unionArcCount--;
                }
            }
        }
        return unionArcCount;
    }

    private static float wrapAngleRad(float a){
        float r = a % Mathf.PI2;
        return r < 0f ? r + Mathf.PI2 : r;
    }

    public static float maxKnownTurretRange(){
        if(cachedMaxTurretRange > 0f) return cachedMaxTurretRange;
        float maxR = 800f;
        if(Vars.content != null){
            Seq<Block> blocks = Vars.content.blocks();
            for(int i = 0; i < blocks.size; i++){
                Block b = blocks.get(i);
                if(b instanceof BaseTurret bt){
                    float r = bt.range;
                    if(bt instanceof ItemTurret it && it.ammoTypes != null){
                        for(BulletType bullet : it.ammoTypes.values()){
                            if(bullet != null && bullet.rangeChange > 0f){
                                r = Math.max(r, bt.range + bullet.rangeChange);
                            }
                        }
                    }
                    if(r > maxR) maxR = r;
                }
            }
        }
        cachedMaxTurretRange = maxR + 160f;
        return cachedMaxTurretRange;
    }

    private static float maxKnownUnitRange(){
        if(cachedMaxUnitRange > 0f) return cachedMaxUnitRange;
        float maxR = 400f;
        if(Vars.content != null){
            Seq<UnitType> units = Vars.content.units();
            for(int i = 0; i < units.size; i++){
                UnitType ut = units.get(i);
                if(ut != null && ut.maxRange > maxR){
                    maxR = ut.maxRange;
                }
            }
        }
        cachedMaxUnitRange = maxR + 80f;
        return cachedMaxUnitRange;
    }

    /**
     * Queries all combat turrets and weaponed units whose range intersects the probe circle
     * {@code (mx, my, probeR)} and populates the internal hit pool. Returns the number of hits found.
     */
    public static int queryThreats(float mx, float my, float probeR, Team viewerTeam, boolean useFog){
        hitCount = 0;
        if(Vars.state == null || Vars.state.teams == null) return 0;

        qMx = mx;
        qMy = my;
        qProbeR = Math.max(0f, probeR);
        qViewerTeam = viewerTeam;
        qUseFog = useFog;

        float turretSearchR = maxKnownTurretRange() + qProbeR;
        // Scan all allocated TeamData slots directly instead of teams.present, which is only refreshed
        // during unpaused Logic.update() ticks (so paused post-load/sandbox turrets still show immediately).
        Team[] allTeams = Team.all;
        for(int t = 0; t < allTeams.length; t++){
            var td = Vars.state.teams.getOrNull(allTeams[t]);
            if(td == null || td.buildings.isEmpty()) continue;
            if(td.turretTree != null){
                td.turretTree.intersect(mx - turretSearchR, my - turretSearchR, turretSearchR * 2f, turretSearchR * 2f, turretQueryConsumer);
            }else{
                var builds = td.buildings;
                for(int i = 0; i < builds.size; i++){
                    turretQueryConsumer.get(builds.get(i));
                }
            }
        }

        float unitSearchR = maxKnownUnitRange() + qProbeR;
        if(Vars.state.isPaused() || Vars.state.updateId == 0){
            // Unit quadtree is only populated during unpaused physics ticks; scan live units directly when paused or pre-tick.
            Seq<Unit> units = Groups.unit.rawSeq();
            for(int i = 0; i < units.size; i++){
                unitQueryConsumer.get(units.get(i));
            }
        }else{
            Units.nearby(mx - unitSearchR, my - unitSearchR, unitSearchR * 2f, unitSearchR * 2f, unitQueryConsumer);
        }
        return hitCount;
    }

    public static int lastQueryHitCount(){
        return hitCount;
    }

    public static String lastQueryHitName(int index){
        return hitPool.get(index).name;
    }

    public static boolean lastQueryHitIsUnit(int index){
        return hitPool.get(index).isUnit;
    }

    public static Color lastQueryHitColor(int index){
        return hitPool.get(index).color;
    }

    // ---- Rendering ----

    public static void draw(Team playerTeam, boolean useFog){
        if(!controller.isActive() || Vars.headless || Core.input == null || Core.camera == null) return;

        Core.camera.bounds(camBounds);
        float mx = Core.input.mouseWorldX();
        float my = Core.input.mouseWorldY();
        float probeR = controller.probeRadiusWorld();
        float opacity = Mathf.clamp(ForkQoL.rangeOpacity, 0.10f, 1.0f);
        float zoomScale = Vars.renderer != null ? Math.max(0.25f, Vars.renderer.getDisplayScale()) : 1f;
        // Keep true vanilla Drawf.dashCircle world weight (>= 1.0) at normal/close zoom,
        // and gently thicken when zoomed far out so dashes remain readable.
        float lineScale = Mathf.clamp(1.2f / zoomScale, 1.0f, 2.4f);
        float pulse = 0.5f + 0.5f * Mathf.sin(Time.globalTime * 0.22f);

        // 1. Gather all combat turrets & weaponed units able to hit the probe circle
        queryThreats(mx, my, probeR, playerTeam, useFog);

        // 2. Pass 1: Per-team combined range zones (flat non-stacking tint + crisp solid outer union edge, no minRange rings)
        drawCombinedTeamRanges(opacity, lineScale);

        // 3. Pass 2: Batched threat highlights (split by blend/texture state to avoid ~4xN SpriteBatch flushes)
        float dashLen = 12f * lineScale;
        float gapLen = 10f * lineScale;
        float arrowLen = 10f * lineScale;
        float arrowHalfW = 4.8f * lineScale;
        float edgeInset = 18f * lineScale;

        boolean anyOnscreen = false;
        boolean anyOffscreenLabel = false;

        // Pass 2a: Footprint tints (normal blend)
        for(int i = 0; i < hitCount; i++){
            ThreatHit h = hitPool.get(i);
            h.offscreen = !camBounds.contains(h.x, h.y);
            h.hasLabel = false;
            if(!h.offscreen){
                anyOnscreen = true;
                if(h.isUnit){
                    float r = h.bodyRadius + 2.5f * lineScale;
                    Draw.color(h.color, (0.16f + 0.08f * pulse) * opacity);
                    Fill.circle(h.x, h.y, r);
                }else{
                    float half = h.bodyRadius;
                    Draw.color(h.color, (0.18f + 0.10f * pulse) * opacity);
                    Fill.rect(h.x, h.y, half * 2f, half * 2f);
                }
            }
        }

        // Pass 2b: All pulsing additive halos in ONE single additive batch
        if(anyOnscreen){
            Draw.blend(Blending.additive);
            float haloSpread = (3.8f + 1.2f * pulse) * lineScale;
            for(int i = 0; i < hitCount; i++){
                ThreatHit h = hitPool.get(i);
                if(h.offscreen) continue;
                if(h.isUnit){
                    float r = h.bodyRadius + 2.5f * lineScale;
                    Lines.stroke(4.0f * lineScale);
                    Draw.color(h.color, (0.34f + 0.14f * pulse) * opacity);
                    Lines.circle(h.x, h.y, r + 1.4f * lineScale);
                }else{
                    float half = h.bodyRadius;
                    drawOutwardHalo(h.x - half, h.y - half, h.x + half, h.y + half, haloSpread, h.color, (0.38f + 0.14f * pulse) * opacity);
                }
            }
            Draw.blend();
        }

        // Pass 2c: Perimeter frames + dashed pointer lines + arrowheads (normal blend)
        for(int i = 0; i < hitCount; i++){
            ThreatHit h = hitPool.get(i);
            Color brightCol = Tmp.c1.set(h.color).lerp(Color.white, 0.18f);

            if(!h.offscreen){
                if(h.isUnit){
                    float r = h.bodyRadius + 2.5f * lineScale;
                    Lines.stroke(3.8f * lineScale);
                    Draw.color(Pal.gray, 0.72f * opacity);
                    Lines.circle(h.x, h.y, r);
                    Lines.stroke(1.7f * lineScale);
                    Draw.color(brightCol, 0.96f * opacity);
                    Lines.circle(h.x, h.y, r);
                }else{
                    float r = h.bodyRadius + 2.0f * lineScale;
                    Lines.stroke(3.8f * lineScale);
                    Draw.color(Pal.gray, 0.76f * opacity);
                    Lines.rect(h.x - r, h.y - r, r * 2f, r * 2f);
                    Lines.stroke(1.7f * lineScale);
                    Draw.color(brightCol, 0.98f * opacity);
                    Lines.rect(h.x - r, h.y - r, r * 2f, r * 2f);
                }
            }

            computeEdgeStartPoint(mx, my, probeR, h.x, h.y, Tmp.v1);
            float sx = Tmp.v1.x, sy = Tmp.v1.y;
            float dx = h.x - sx;
            float dy = h.y - sy;
            float segDist = Mathf.len(dx, dy);
            if(segDist <= 1f) continue;

            float ux = dx / segDist;
            float uy = dy / segDist;
            float ex, ey;
            if(h.offscreen){
                clipRayToRect(sx, sy, h.x, h.y, camBounds, edgeInset, clipOut);
                ex = clipOut.x;
                ey = clipOut.y;
            }else{
                float stopPad = h.bodyRadius + 3.2f * lineScale;
                if(segDist <= stopPad + arrowLen * 0.5f) continue;
                ex = h.x - ux * stopPad;
                ey = h.y - uy * stopPad;
            }

            // Pull line end back slightly so dashed segment meets the base of the arrowhead cleanly
            float lineEndX = ex - ux * (arrowLen * 0.72f);
            float lineEndY = ey - uy * (arrowLen * 0.72f);
            if((lineEndX - sx) * ux + (lineEndY - sy) * uy > 1f){
                drawDashedSegment(sx, sy, lineEndX, lineEndY, dashLen, gapLen, 3.2f * lineScale, Pal.gray, 0.58f * opacity);
                drawDashedSegment(sx, sy, lineEndX, lineEndY, dashLen, gapLen, 1.3f * lineScale, h.color, 0.94f * opacity);
            }

            // Arrowhead pointing to the turret/unit
            drawArrowHead(ex, ey, ux, uy, arrowLen, arrowHalfW, brightCol, 0.96f * opacity);

            // Defer off-screen threat distance tag for single font pass
            if(h.offscreen && Fonts.outline != null){
                int tilesAway = Mathf.round(Mathf.dst(mx, my, h.x, h.y) / Vars.tilesize);
                if(h.cachedTilesAway != tilesAway || !h.name.equals(h.cachedTagName)){
                    h.cachedTilesAway = tilesAway;
                    h.cachedTagName = h.name;
                    h.cachedTag = h.name + " " + tilesAway + "t";
                }
                h.labelX = ex - ux * (22f * lineScale);
                h.labelY = ey - uy * (16f * lineScale);
                h.hasLabel = true;
                anyOffscreenLabel = true;
            }
        }

        // 4. Pass 3: Mouse probe circle (larger vanilla-style dashes, slow calm spin while holding)
        boolean holdingNow = controller.isHolding();
        Color probeColor = holdingNow ? Pal.accent : Color.white;
        if(probeR > 0.5f){
            Draw.color(probeColor, (holdingNow ? 0.08f : 0.045f) * opacity);
            Fill.circle(mx, my, probeR);

            drawRotatedDashCircle(mx, my, probeR, controller.dashSpinDeg(), dashLen, gapLen, 3.2f * lineScale, Pal.gray, 0.62f * opacity);
            drawRotatedDashCircle(mx, my, probeR, controller.dashSpinDeg(), dashLen, gapLen, 1.35f * lineScale, probeColor, (holdingNow ? 0.98f : 0.88f) * opacity);
        }

        // Crisp center reticle
        float ret = 5.0f * lineScale;
        Lines.stroke(2.8f * lineScale);
        Draw.color(Pal.gray, 0.64f * opacity);
        Lines.line(mx - ret, my, mx + ret, my);
        Lines.line(mx, my - ret, mx, my + ret);
        Lines.stroke(1.2f * lineScale);
        Draw.color(probeColor, 0.94f * opacity);
        Lines.line(mx - ret, my, mx + ret, my);
        Lines.line(mx, my - ret, mx, my + ret);

        // 5. Pass 4: All text labels (off-screen threat tags + holding radius) in ONE single font batch
        if((anyOffscreenLabel || holdingNow) && Fonts.outline != null){
            Font font = Fonts.outline;
            Font.FontData data = font.getData();
            boolean prevInt = font.usesIntegerPositions();
            float prevScaleX = data.scaleX;
            float prevScaleY = data.scaleY;
            font.setUseIntegerPositions(false);

            if(anyOffscreenLabel){
                data.setScale(0.24f * lineScale);
                for(int i = 0; i < hitCount; i++){
                    ThreatHit h = hitPool.get(i);
                    if(!h.hasLabel) continue;
                    Color brightCol = Tmp.c1.set(h.color).lerp(Color.white, 0.18f);
                    font.setColor(brightCol.r, brightCol.g, brightCol.b, opacity);
                    font.draw(h.cachedTag, h.labelX, h.labelY, 0f, Align.center, false);
                }
            }

            if(holdingNow){
                String radText = controller.probeRadiusTiles() <= 0.05f
                    ? (Core.bundle != null ? Core.bundle.get("rangeviewer.point", "0t (Point)") : "0t (Point)")
                    : (Mathf.round(controller.probeRadiusTiles()) + "t");
                data.setScale(0.26f * lineScale);
                font.setColor(Pal.accent);
                font.draw(radText, mx, my + probeR + 12f * lineScale, 0f, Align.center, false);
            }

            data.setScale(prevScaleX, prevScaleY);
            font.setUseIntegerPositions(prevInt);
            font.setColor(Color.white);
        }

        Draw.reset();
    }

    private static void drawCombinedTeamRanges(float opacity, float lineScale){
        if(hitCount <= 0) return;

        teamOrder.clear();
        for(int i = 0; i < hitCount; i++){
            Team tm = hitPool.get(i).team;
            if(!teamOrder.contains(tm, true)){
                teamOrder.add(tm);
            }
        }

        FrameBuffer fbo = Vars.renderer != null ? Vars.renderer.effectBuffer : null;
        boolean canUseFbo = fbo != null && Core.graphics != null && Core.graphics.getWidth() > 0 && Core.graphics.getHeight() > 0;

        for(int ti = 0; ti < teamOrder.size; ti++){
            Team tm = teamOrder.get(ti);
            teamHitIndices.clear();
            circleScratch.clear();
            Color teamColor = tm.color != null ? tm.color : Color.white;

            for(int i = 0; i < hitCount; i++){
                ThreatHit h = hitPool.get(i);
                if(h.team == tm){
                    teamHitIndices.add(i);
                    circleScratch.add(h.x, h.y, h.range);
                    teamColor = h.color;
                }
            }
            if(teamHitIndices.size == 0) continue;

            // 1a. Subtle flat non-stacking interior zone tint
            float tintAlpha = ZONE_TINT_ALPHA * opacity;
            if(teamHitIndices.size == 1){
                ThreatHit single = hitPool.get(teamHitIndices.get(0));
                Draw.color(teamColor, tintAlpha);
                Fill.circle(single.x, single.y, single.range);
            }else if(canUseFbo){
                int gw = Core.graphics.getWidth();
                int gh = Core.graphics.getHeight();
                if(fbo.getWidth() != gw || fbo.getHeight() != gh){
                    fbo.resize(gw, gh);
                }
                Draw.flush();
                fbo.begin(Color.clear);
                try{
                    Draw.color(Color.white, 1f);
                    for(int k = 0; k < teamHitIndices.size; k++){
                        ThreatHit h = hitPool.get(teamHitIndices.get(k));
                        Fill.circle(h.x, h.y, h.range);
                    }
                    Draw.flush();
                }finally{
                    fbo.end();
                }
                Draw.color(teamColor, tintAlpha);
                Draw.rect(Draw.wrap(fbo.getTexture()), Core.camera.position.x, Core.camera.position.y, Core.camera.width, -Core.camera.height);
                Draw.flush();
            }

            // 1b. Exact analytical solid outer union edge (gray shadow + bright team stroke)
            int arcCount = computeUnionArcsIntoPool(circleScratch);
            if(arcCount > 0){
                drawSolidUnionArcs(arcCount, 3.4f * lineScale, Pal.gray, 0.50f * opacity, lineScale);
                drawSolidUnionArcs(arcCount, 1.5f * lineScale, teamColor, 0.90f * opacity, lineScale);
            }
        }
    }

    private static void drawSolidUnionArcs(int arcCount, float stroke, Color color, float alpha, float lineScale){
        Lines.stroke(stroke);
        Draw.color(color, alpha);
        float maxStepPx = Math.max(4f, 10f * lineScale);

        for(int i = 0; i < arcCount; i++){
            UnionArc a = unionArcPool.get(i);
            float span = a.endRad - a.startRad;
            if(span <= UNION_EPS || a.radius <= UNION_EPS) continue;

            boolean full = a.isFullCircle();
            int segs = Mathf.clamp(Mathf.ceil((span * a.radius) / maxStepPx), full ? 24 : 2, 128);
            Lines.beginLine();
            int limit = full ? segs : segs + 1;
            for(int s = 0; s < limit; s++){
                float ang = a.startRad + span * ((float)s / segs);
                Lines.linePoint(a.cx + Mathf.cos(ang) * a.radius, a.cy + Mathf.sin(ang) * a.radius);
            }
            Lines.endLine(full);
        }
    }

    private static void drawOutwardHalo(float x0, float y0, float x1, float y1, float spread, Color color, float innerAlpha){
        float innerCol = Tmp.c2.set(color).a(innerAlpha).toFloatBits();
        float outerCol = Tmp.c3.set(color).a(0f).toFloatBits();
        float ox0 = x0 - spread, ox1 = x1 + spread, oy0 = y0 - spread, oy1 = y1 + spread;

        Fill.quad(x0, y0, innerCol, x1, y0, innerCol, ox1, oy0, outerCol, ox0, oy0, outerCol);
        Fill.quad(x1, y0, innerCol, x1, y1, innerCol, ox1, oy1, outerCol, ox1, oy0, outerCol);
        Fill.quad(x1, y1, innerCol, x0, y1, innerCol, ox0, oy1, outerCol, ox1, oy1, outerCol);
        Fill.quad(x0, y1, innerCol, x0, y0, innerCol, ox0, oy0, outerCol, ox0, oy1, outerCol);
    }

    private static void drawDashedSegment(float x1, float y1, float x2, float y2, float dashLen, float gapLen, float stroke, Color color, float alpha){
        float dx = x2 - x1;
        float dy = y2 - y1;
        float total = Mathf.len(dx, dy);
        if(total <= 0.1f) return;
        float ux = dx / total;
        float uy = dy / total;
        float step = Math.max(1f, dashLen + gapLen);

        Lines.stroke(stroke);
        Draw.color(color, alpha);
        for(float p = 0f; p < total; p += step){
            float end = Math.min(total, p + dashLen);
            Lines.line(x1 + ux * p, y1 + uy * p, x1 + ux * end, y1 + uy * end, false);
        }
    }

    private static void drawRotatedDashCircle(float cx, float cy, float radius, float startAngleDeg, float dashLen, float gapLen, float stroke, Color color, float alpha){
        float circumference = Mathf.PI2 * radius;
        int dashes = Mathf.clamp(Mathf.round(circumference / Math.max(2f, dashLen + gapLen)), 6, 96);
        float slotDeg = 360f / dashes;
        float dashDeg = slotDeg * (dashLen / Math.max(1f, dashLen + gapLen));

        Lines.stroke(stroke);
        Draw.color(color, alpha);
        for(int i = 0; i < dashes; i++){
            float a0 = startAngleDeg + i * slotDeg;
            float a1 = a0 + dashDeg;
            int sub = Math.max(1, Mathf.ceil(dashDeg / 10f));
            float prevX = cx + Angles.trnsx(a0, radius);
            float prevY = cy + Angles.trnsy(a0, radius);
            for(int s = 1; s <= sub; s++){
                float a = Mathf.lerp(a0, a1, (float)s / sub);
                float nx = cx + Angles.trnsx(a, radius);
                float ny = cy + Angles.trnsy(a, radius);
                Lines.line(prevX, prevY, nx, ny, false);
                prevX = nx;
                prevY = ny;
            }
        }
    }

    private static void drawArrowHead(float tipX, float tipY, float ux, float uy, float len, float halfW, Color color, float alpha){
        float bx = tipX - ux * len;
        float by = tipY - uy * len;
        float px = -uy * halfW;
        float py = ux * halfW;

        Draw.color(Pal.gray, alpha * 0.65f);
        float pad = len * 0.18f;
        Fill.tri(
            tipX + ux * pad, tipY + uy * pad,
            bx - ux * pad + px * 1.25f, by - uy * pad + py * 1.25f,
            bx - ux * pad - px * 1.25f, by - uy * pad - py * 1.25f
        );

        Draw.color(color, alpha);
        Fill.tri(tipX, tipY, bx + px, by + py, bx - px, by - py);
    }

    private static void drawWorldTag(String text, float x, float y, Color color, float scale){
        Font font = Fonts.outline;
        Font.FontData data = font.getData();
        boolean prevInt = font.usesIntegerPositions();
        float prevSX = data.scaleX;
        float prevSY = data.scaleY;

        font.setUseIntegerPositions(false);
        data.setScale(scale);
        font.setColor(color);
        font.draw(text, x, y, 0f, Align.center, false);

        data.setScale(prevSX, prevSY);
        font.setUseIntegerPositions(prevInt);
        font.setColor(Color.white);
    }
}
