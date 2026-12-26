package mindustry.entities;

import arc.func.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.async.*;
import mindustry.gen.*;
import mindustry.world.*;

import static mindustry.Vars.*;

public class EntityCollisions{
    //move in 1-unit chunks (can this be made more efficient?)
    private static final float seg = 1f, maxDelta = 1000f;

    //tile collisions
    private Vec2 vector = new Vec2(), l1 = new Vec2();
    private Rect r1 = new Rect(), r2 = new Rect(), tmp = new Rect();

    //entity collisions
    private Seq<Hitboxc> arrOut = new Seq<>(Hitboxc.class);
    private Cons<Hitboxc> hitCons = this::updateCollision;
    private Cons<QuadTree> treeCons = tree -> tree.intersect(r2, arrOut);

    public void moveCheck(Hitboxc entity, float deltax, float deltay, SolidPred solidCheck){
        if(!solidCheck.solid(entity.tileX(), entity.tileY())){
            move(entity, deltax, deltay, solidCheck);
        }
    }

    public void move(Hitboxc entity, float deltax, float deltay){
        move(entity, deltax, deltay, EntityCollisions::solid);
    }

    public void move(Hitboxc entity, float deltax, float deltay, SolidPred solidCheck){
        //check for NaN
        if((Math.abs(deltax) < 0.0001f && Math.abs(deltay) < 0.0001f) || deltax != deltax || deltay != deltay) return;

        deltax = Mathf.clamp(deltax, -maxDelta, maxDelta);
        deltay = Mathf.clamp(deltay, -maxDelta, maxDelta);

        boolean movedx = false;
        entity.hitboxTile(r1);
        int r = Math.max(Math.round(r1.width / tilesize), 1);

        while(Math.abs(deltax) > 0 || !movedx){
            movedx = true;
            moveDelta(entity, Math.min(Math.abs(deltax), seg) * Mathf.sign(deltax), 0, r, true, solidCheck);

            if(Math.abs(deltax) >= seg){
                deltax -= seg * Mathf.sign(deltax);
            }else{
                deltax = 0f;
            }
        }

        boolean movedy = false;

        while(Math.abs(deltay) > 0 || !movedy){
            movedy = true;
            moveDelta(entity, 0, Math.min(Math.abs(deltay), seg) * Mathf.sign(deltay), r, false, solidCheck);

            if(Math.abs(deltay) >= seg){
                deltay -= seg * Mathf.sign(deltay);
            }else{
                deltay = 0f;
            }
        }
    }

    public void moveDelta(Hitboxc entity, float deltax, float deltay, int r, boolean x, SolidPred solidCheck){
        entity.hitboxTile(r1);
        entity.hitboxTile(r2);
        r1.x += deltax;
        r1.y += deltay;

        int tilex = Math.round((r1.x + r1.width / 2) / tilesize), tiley = Math.round((r1.y + r1.height / 2) / tilesize);

        for(int dx = -r; dx <= r; dx++){
            for(int dy = -r; dy <= r; dy++){
                int wx = dx + tilex, wy = dy + tiley;
                if(solidCheck.solid(wx, wy)){
                    tmp.setSize(tilesize).setCenter(wx * tilesize, wy * tilesize);

                    if(tmp.overlaps(r1)){
                        Vec2 v = Geometry.overlap(r1, tmp, x);
                        r1.x += v.x;
                        r1.y += v.y;
                    }
                }
            }
        }

        entity.trns(r1.x - r2.x, r1.y - r2.y);
    }

    public boolean overlapsTile(Rect rect, @Nullable SolidPred solidChecker){
        if(solidChecker == null) return false;

        rect.getCenter(vector);
        int r = Math.max(Math.round(r1.width / tilesize), 1);

        //assumes tiles are centered
        int tilex = Math.round(vector.x / tilesize);
        int tiley = Math.round(vector.y / tilesize);

        for(int dx = -r; dx <= r; dx++){
            for(int dy = -r; dy <= r; dy++){
                int wx = dx + tilex, wy = dy + tiley;
                if(solidChecker.solid(wx, wy)){

                    if(r2.setCentered(wx * tilesize, wy * tilesize, tilesize).overlaps(rect)){
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    public <T extends Hitboxc> void updatePhysics(EntityGroup<T> group){
        if((group.tree() instanceof SpatialGridQuadTree) != MultiCoreConfig.useSpatialGrid()){
            Rect b = group.tree().bounds;
            group.resize(b.x, b.y, b.width, b.height);
        }
        Seq<T> seq = group.rawSeq();
        group.tree().fill(seq);

        Object[] items = seq.items;
        for(int i = 0, n = seq.size; i < n; i++){
            ((Hitboxc)items[i]).updateLastPosition();
        }
    }

    public static boolean legsSolid(int x, int y){
        Tile tile = world.tile(x, y);
        return tile == null || tile.legSolid();
    }

    public static boolean waterSolid(int x, int y){
        Tile tile = world.tile(x, y);
        return tile == null || tile.solid() || !tile.floor().isLiquid;
    }

    public static boolean solid(int x, int y){
        Tile tile = world.tile(x, y);
        return tile == null || tile.solid();
    }

    private void checkCollide(Hitboxc a, Hitboxc b){
        a.hitbox(this.r1);
        b.hitbox(this.r2);

        r1.x += (a.lastX() - a.getX());
        r1.y += (a.lastY() - a.getY());
        r2.x += (b.lastX() - b.getX());
        r2.y += (b.lastY() - b.getY());

        float vax = a.getX() - a.lastX();
        float vay = a.getY() - a.lastY();
        float vbx = b.getX() - b.lastX();
        float vby = b.getY() - b.lastY();

        if(a != b && a.collides(b) && b.collides(a)){
            l1.set(a.getX(), a.getY());
            boolean collide = r1.overlaps(r2) || collide(r1.x, r1.y, r1.width, r1.height, vax, vay,
            r2.x, r2.y, r2.width, r2.height, vbx, vby, l1);
            if(collide){
                a.collision(b, l1.x, l1.y);
                b.collision(a, l1.x, l1.y);
            }
        }
    }

    public static boolean collide(float x1, float y1, float w1, float h1, float vx1, float vy1,
                            float x2, float y2, float w2, float h2, float vx2, float vy2, Vec2 out){
        float px = vx1, py = vy1;

        vx1 -= vx2;
        vy1 -= vy2;

        float xInvEntry, yInvEntry;
        float xInvExit, yInvExit;

        if(vx1 > 0.0f){
            xInvEntry = x2 - (x1 + w1);
            xInvExit = (x2 + w2) - x1;
        }else{
            xInvEntry = (x2 + w2) - x1;
            xInvExit = x2 - (x1 + w1);
        }

        if(vy1 > 0.0f){
            yInvEntry = y2 - (y1 + h1);
            yInvExit = (y2 + h2) - y1;
        }else{
            yInvEntry = (y2 + h2) - y1;
            yInvExit = y2 - (y1 + h1);
        }

        float xEntry = xInvEntry / vx1;
        float xExit = xInvExit / vx1;
        float yEntry = yInvEntry / vy1;
        float yExit = yInvExit / vy1;

        float entryTime = Math.max(xEntry, yEntry);
        float exitTime = Math.min(xExit, yExit);

        if(entryTime > exitTime || xExit < 0.0f || yExit < 0.0f || xEntry > 1.0f || yEntry > 1.0f){
            return false;
        }else{
            float dx = x1 + w1 / 2f + px * entryTime;
            float dy = y1 + h1 / 2f + py * entryTime;

            out.set(dx, dy);

            return true;
        }
    }

    //parallel broadphase scratch per worker slice
    private static final int maxSlices = MultiCoreConfig.workerThreads + 1;
    private final WorkerScratch[] workerScratches = new WorkerScratch[maxSlices];

    {
        for(int i = 0; i < workerScratches.length; i++){
            workerScratches[i] = new WorkerScratch();
        }
    }

    private static final class WorkerScratch{
        final Rect r1 = new Rect(), r2 = new Rect(), merged = new Rect();
        final Vec2 l1 = new Vec2();
        final Seq<Hitboxc> arrOut = new Seq<>(Hitboxc.class);
        final Cons<QuadTree> treeCons = tree -> tree.intersect(merged, arrOut);
        final Seq<Hitboxc> hitA = new Seq<>(false, 64, Hitboxc.class);
        final Seq<Hitboxc> hitB = new Seq<>(false, 64, Hitboxc.class);
        final FloatSeq hitX = new FloatSeq(false, 64);
        final FloatSeq hitY = new FloatSeq(false, 64);

        void clearHits(){
            hitA.size = 0;
            hitB.size = 0;
            hitX.size = 0;
            hitY.size = 0;
        }
    }

    @SuppressWarnings("unchecked")
    public <T extends Hitboxc> void collide(EntityGroup<T> groupa){
        int total = groupa.size();
        if(!MultiCoreConfig.useParallelCollisions(total)){
            groupa.each((Cons<T>)hitCons);
            return;
        }

        // Pre-initialize per-team QuadTrees before concurrent reads
        var present = state.teams.present;
        for(int i = 0; i < present.size; i++){
            present.items[i].tree();
        }

        T[] items = groupa.rawSeq().items;
        int minPerSlice = 64;
        int sliceCount = Math.min(maxSlices, Math.max(1, total / minPerSlice));

        if(sliceCount <= 1){
            groupa.each((Cons<T>)hitCons);
            return;
        }

        ParallelContext.forEachRange(total, minPerSlice, false, (sliceIdx, start, end) -> {
            WorkerScratch ws = workerScratches[sliceIdx];
            ws.clearHits();
            for(int i = start; i < end; i++){
                collectCollisions(items[i], ws);
            }
        });

        // Deterministic main-thread collision application
        applyCollectedHits(sliceCount);
    }

    public void resetCollectedHits(){
        for(int s = 0; s < workerScratches.length; s++){
            workerScratches[s].clearHits();
        }
    }

    public void collectBulletCollisions(Bullet b, int sliceIdx){
        collectCollisions(b, workerScratches[sliceIdx]);
    }

    public void applyCollectedHits(){
        applyCollectedHits(workerScratches.length);
    }

    private void applyCollectedHits(int sliceCount){
        for(int s = 0; s < sliceCount; s++){
            WorkerScratch ws = workerScratches[s];
            int count = ws.hitA.size;
            if(count == 0) continue;
            Hitboxc[] aItems = ws.hitA.items;
            Hitboxc[] bItems = ws.hitB.items;
            float[] hx = ws.hitX.items;
            float[] hy = ws.hitY.items;
            for(int i = 0; i < count; i++){
                Hitboxc a = aItems[i];
                Hitboxc b = bItems[i];
                if(a.isAdded() && b.isAdded() && a.collides(b) && b.collides(a)){
                    a.collision(b, hx[i], hy[i]);
                    b.collision(a, hx[i], hy[i]);
                }
                aItems[i] = null;
                bItems[i] = null;
            }
            ws.clearHits();
        }
    }

    private void collectCollisions(Hitboxc solid, WorkerScratch ws){
        if(solid == null || !solid.isAdded()) return;
        if(solid instanceof Bullet b && (b.type == null || !b.type.collides || b.stickyTarget != null || (!b.type.collidesAir && !b.type.collidesGround))) return;

        solid.hitbox(ws.r1);
        float vax = solid.getX() - solid.lastX();
        float vay = solid.getY() - solid.lastY();
        float aW = ws.r1.width, aH = ws.r1.height;
        float aPrevX = ws.r1.x - vax, aPrevY = ws.r1.y - vay;

        ws.merged.set(ws.r1);
        ws.r1.setPosition(aPrevX, aPrevY);
        ws.merged.merge(ws.r1);

        ws.arrOut.size = 0;
        solid.getCollisions(ws.treeCons);

        var items = ws.arrOut.items;
        int size = ws.arrOut.size;

        float mx1 = ws.merged.x, my1 = ws.merged.y;
        float mx2 = mx1 + ws.merged.width, my2 = my1 + ws.merged.height;

        for(int i = 0; i < size; i++){
            Hitboxc sc = items[i];
            if(sc == solid || !solid.collides(sc) || !sc.collides(solid)) continue;

            sc.hitbox(ws.r2);
            float bx = ws.r2.x, by = ws.r2.y, bw = ws.r2.width, bh = ws.r2.height;
            if(bx >= mx2 || bx + bw <= mx1 || by >= my2 || by + bh <= my1) continue;

            float vbx = sc.getX() - sc.lastX();
            float vby = sc.getY() - sc.lastY();
            float bPrevX = bx - vbx;
            float bPrevY = by - vby;
            ws.l1.set(solid.getX(), solid.getY());
            boolean overlapsPrev = aPrevX < bPrevX + bw && aPrevX + aW > bPrevX && aPrevY < bPrevY + bh && aPrevY + aH > bPrevY;
            if(overlapsPrev || collide(aPrevX, aPrevY, aW, aH, vax, vay,
                bPrevX, bPrevY, bw, bh, vbx, vby, ws.l1)){
                ws.hitA.add(solid);
                ws.hitB.add(sc);
                ws.hitX.add(ws.l1.x);
                ws.hitY.add(ws.l1.y);
            }
        }
    }

    public void updateCollision(Hitboxc solid){
        if(solid == null || !solid.isAdded()) return;
        if(solid instanceof Bullet b && (b.type == null || !b.type.collides || b.stickyTarget != null || (!b.type.collidesAir && !b.type.collidesGround))) return;

        solid.hitbox(r1);
        r1.x += (solid.lastX() - solid.getX());
        r1.y += (solid.lastY() - solid.getY());

        solid.hitbox(r2);
        r2.merge(r1);

        arrOut.clear();

        //get all targets based on what entity wants to collide with
        solid.getCollisions(treeCons);

        var items = arrOut.items;
        int size = arrOut.size;

        for(int i = 0; i < size; i++){
            Hitboxc sc = items[i];
            sc.hitbox(r1);
            if(r2.overlaps(r1)){
                checkCollide(solid, sc);
                //break out of loop when this object hits something
                if(!solid.isAdded()) return;
            }
        }
    }

    public interface SolidPred{
        boolean solid(int x, int y);
    }
}