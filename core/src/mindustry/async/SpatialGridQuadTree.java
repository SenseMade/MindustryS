package mindustry.async;

import arc.func.*;
import arc.math.*;
import arc.math.geom.*;
import arc.math.geom.QuadTree.*;
import arc.struct.*;
import arc.util.*;

import java.util.*;

/**
 * Uniform spatial hash grid drop-in replacement for Arc's {@link QuadTree}.
 * Eliminates per-tick recursive tree-node allocation and pointer-chasing during {@code fill()}
 * while supporting lock-free concurrent read-only queries with zero heap allocations.
 */
@SuppressWarnings("unchecked")
public final class SpatialGridQuadTree<T extends QuadTreeObject> extends QuadTree<T>{
    private static final float targetCellSize = 64f;
    private static final int maxDim = 256;
    private static final int maxCellsPerObject = 16;

    private final float originX, originY, invCellW, invCellH;
    private final int cols, rows;
    private final int[] cellHead;
    private int[] dirtyCells;
    private int dirtyCount;

    private Object[] objItems = new Object[128];
    private float[] objMinX = new float[128];
    private float[] objMinY = new float[128];
    private float[] objMaxX = new float[128];
    private float[] objMaxY = new float[128];
    private int[] objCx1 = new int[128];
    private int[] objCy1 = new int[128];
    private int objCount;

    private int[] nodeObj = new int[256];
    private int[] nodeNext = new int[256];
    private int nodeCount;

    private int[] largeObjs = new int[32];
    private int largeCount;

    private final Rect insertTmp = new Rect();

    public SpatialGridQuadTree(Rect bounds){
        super(bounds);
        float safeW = Math.max(1f, bounds.width);
        float safeH = Math.max(1f, bounds.height);
        this.originX = bounds.x;
        this.originY = bounds.y;
        this.cols = Math.max(1, Math.min(maxDim, Mathf.ceil(safeW / targetCellSize)));
        this.rows = Math.max(1, Math.min(maxDim, Mathf.ceil(safeH / targetCellSize)));
        this.invCellW = this.cols / safeW;
        this.invCellH = this.rows / safeH;

        int cellTotal = this.cols * this.rows;
        this.cellHead = new int[cellTotal];
        Arrays.fill(this.cellHead, -1);
        this.dirtyCells = new int[Math.min(cellTotal, 512)];
    }

    private int clampX(float wx){
        float fx = (wx - originX) * invCellW;
        if(fx <= 0f) return 0;
        int cx = (int)fx;
        return cx >= cols ? cols - 1 : cx;
    }

    private int clampY(float wy){
        float fy = (wy - originY) * invCellH;
        if(fy <= 0f) return 0;
        int cy = (int)fy;
        return cy >= rows ? rows - 1 : cy;
    }

    private void linkCell(int cell, int objIdx){
        int[] heads = this.cellHead;
        int prev = heads[cell];
        if(prev == -1){
            if(dirtyCount >= dirtyCells.length){
                dirtyCells = Arrays.copyOf(dirtyCells, dirtyCells.length * 2);
            }
            dirtyCells[dirtyCount++] = cell;
        }
        int nIdx = nodeCount;
        if(nIdx >= nodeObj.length){
            int nextCap = nodeObj.length * 2;
            nodeObj = Arrays.copyOf(nodeObj, nextCap);
            nodeNext = Arrays.copyOf(nodeNext, nextCap);
        }
        nodeObj[nIdx] = objIdx;
        nodeNext[nIdx] = prev;
        heads[cell] = nIdx;
        nodeCount = nIdx + 1;
    }

    @Override
    public void clear(){
        int[] heads = this.cellHead;
        int[] dirty = this.dirtyCells;
        for(int i = 0, n = dirtyCount; i < n; i++){
            heads[dirty[i]] = -1;
        }
        dirtyCount = 0;

        if(objCount > 0){
            Arrays.fill(objItems, 0, objCount, null);
            objCount = 0;
        }
        nodeCount = 0;
        largeCount = 0;
        totalObjects = 0;
    }

    @Override
    public void insert(T obj){
        if(obj == null) return;
        obj.hitbox(insertTmp);
        float minX = insertTmp.x;
        float minY = insertTmp.y;
        float maxX = minX + insertTmp.width;
        float maxY = minY + insertTmp.height;

        int ocx1 = clampX(minX);
        int ocx2 = clampX(maxX);
        int ocy1 = clampY(minY);
        int ocy2 = clampY(maxY);
        if(ocx2 < ocx1) ocx2 = ocx1;
        if(ocy2 < ocy1) ocy2 = ocy1;

        int idx = objCount;
        if(idx >= objItems.length){
            int nextCap = objItems.length * 2;
            objItems = Arrays.copyOf(objItems, nextCap);
            objMinX = Arrays.copyOf(objMinX, nextCap);
            objMinY = Arrays.copyOf(objMinY, nextCap);
            objMaxX = Arrays.copyOf(objMaxX, nextCap);
            objMaxY = Arrays.copyOf(objMaxY, nextCap);
            objCx1 = Arrays.copyOf(objCx1, nextCap);
            objCy1 = Arrays.copyOf(objCy1, nextCap);
        }

        objItems[idx] = obj;
        objMinX[idx] = minX;
        objMinY[idx] = minY;
        objMaxX[idx] = maxX;
        objMaxY[idx] = maxY;
        objCount = idx + 1;
        totalObjects++;

        // Fast path: 99% of units and bullets fit inside a single 64x64 cell.
        // Mark objCx1[idx] = -1 so queries skip multi-cell deduplication checks in 1 branch.
        if(ocx1 == ocx2 && ocy1 == ocy2){
            objCx1[idx] = -1;
            linkCell(ocy1 * cols + ocx1, idx);
            return;
        }

        objCx1[idx] = ocx1;
        objCy1[idx] = ocy1;

        int spanCells = (ocx2 - ocx1 + 1) * (ocy2 - ocy1 + 1);
        if(spanCells > maxCellsPerObject){
            if(largeCount >= largeObjs.length){
                largeObjs = Arrays.copyOf(largeObjs, largeObjs.length * 2);
            }
            largeObjs[largeCount++] = idx;
            return;
        }

        int w = this.cols;
        for(int cy = ocy1; cy <= ocy2; cy++){
            int rowBase = cy * w;
            for(int cx = ocx1; cx <= ocx2; cx++){
                linkCell(rowBase + cx, idx);
            }
        }
    }

    @Override
    public void fill(Seq<T> objs){
        clear();
        Object[] items = objs.items;
        for(int i = 0, n = objs.size; i < n; i++){
            insert((T)items[i]);
        }
    }

    @Override
    public boolean remove(T obj){
        if(obj == null || objCount == 0) return false;
        Object[] items = this.objItems;
        for(int i = 0, n = objCount; i < n; i++){
            if(items[i] == obj){
                items[i] = null;
                totalObjects--;
                return true;
            }
        }
        return false;
    }

    @Override
    public void intersect(Rect toCheck, Cons<T> out){
        intersect(toCheck.x, toCheck.y, toCheck.width, toCheck.height, out);
    }

    @Override
    public void intersect(Rect toCheck, Seq<T> out){
        intersect(toCheck.x, toCheck.y, toCheck.width, toCheck.height, out);
    }

    @Override
    public void intersect(float x, float y, float width, float height, Seq<T> out){
        if(totalObjects == 0) return;
        float qx2 = x + width, qy2 = y + height;

        Object[] items = this.objItems;
        float[] minX = this.objMinX, minY = this.objMinY, maxX = this.objMaxX, maxY = this.objMaxY;

        for(int i = 0, ln = largeCount; i < ln; i++){
            int idx = largeObjs[i];
            T obj = (T)items[idx];
            if(obj != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y){
                out.add(obj);
            }
        }

        int qcx1 = clampX(x), qcx2 = clampX(qx2);
        int qcy1 = clampY(y), qcy2 = clampY(qy2);
        if(qcx2 < qcx1 || qcy2 < qcy1) return;

        int[] heads = this.cellHead, nObj = this.nodeObj, nNext = this.nodeNext;
        int[] cx1Arr = this.objCx1, cy1Arr = this.objCy1;
        int w = this.cols;

        for(int cy = qcy1; cy <= qcy2; cy++){
            int rowBase = cy * w;
            for(int cx = qcx1; cx <= qcx2; cx++){
                int node = heads[rowBase + cx];
                while(node != -1){
                    int idx = nObj[node];
                    int c1 = cx1Arr[idx];
                    if(c1 < 0 || (cx == Math.max(c1, qcx1) && cy == Math.max(cy1Arr[idx], qcy1))){
                        T obj = (T)items[idx];
                        if(obj != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y){
                            out.add(obj);
                        }
                    }
                    node = nNext[node];
                }
            }
        }
    }

    @Override
    public void intersect(float x, float y, float width, float height, Cons<T> out){
        if(totalObjects == 0) return;
        float qx2 = x + width, qy2 = y + height;

        Object[] items = this.objItems;
        float[] minX = this.objMinX, minY = this.objMinY, maxX = this.objMaxX, maxY = this.objMaxY;

        for(int i = 0, ln = largeCount; i < ln; i++){
            int idx = largeObjs[i];
            T obj = (T)items[idx];
            if(obj != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y){
                out.get(obj);
            }
        }

        int qcx1 = clampX(x), qcx2 = clampX(qx2);
        int qcy1 = clampY(y), qcy2 = clampY(qy2);
        if(qcx2 < qcx1 || qcy2 < qcy1) return;

        int[] heads = this.cellHead, nObj = this.nodeObj, nNext = this.nodeNext;
        int[] cx1Arr = this.objCx1, cy1Arr = this.objCy1;
        int w = this.cols;

        for(int cy = qcy1; cy <= qcy2; cy++){
            int rowBase = cy * w;
            for(int cx = qcx1; cx <= qcx2; cx++){
                int node = heads[rowBase + cx];
                while(node != -1){
                    int idx = nObj[node];
                    int c1 = cx1Arr[idx];
                    if(c1 < 0 || (cx == Math.max(c1, qcx1) && cy == Math.max(cy1Arr[idx], qcy1))){
                        T obj = (T)items[idx];
                        if(obj != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y){
                            out.get(obj);
                        }
                    }
                    node = nNext[node];
                }
            }
        }
    }

    @Override
    public boolean intersect(float x, float y, float width, float height, Boolf<T> out){
        return find(x, y, width, height, out) != null;
    }

    @Override
    public @Nullable T find(float x, float y, float width, float height, Boolf<T> out){
        if(totalObjects == 0) return null;
        float qx2 = x + width, qy2 = y + height;

        Object[] items = this.objItems;
        float[] minX = this.objMinX, minY = this.objMinY, maxX = this.objMaxX, maxY = this.objMaxY;

        for(int i = 0, ln = largeCount; i < ln; i++){
            int idx = largeObjs[i];
            T obj = (T)items[idx];
            if(obj != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y && out.get(obj)){
                return obj;
            }
        }

        int qcx1 = clampX(x), qcx2 = clampX(qx2);
        int qcy1 = clampY(y), qcy2 = clampY(qy2);
        if(qcx2 < qcx1 || qcy2 < qcy1) return null;

        int[] heads = this.cellHead, nObj = this.nodeObj, nNext = this.nodeNext;
        int[] cx1Arr = this.objCx1, cy1Arr = this.objCy1;
        int w = this.cols;

        for(int cy = qcy1; cy <= qcy2; cy++){
            int rowBase = cy * w;
            for(int cx = qcx1; cx <= qcx2; cx++){
                int node = heads[rowBase + cx];
                while(node != -1){
                    int idx = nObj[node];
                    int c1 = cx1Arr[idx];
                    if(c1 < 0 || (cx == Math.max(c1, qcx1) && cy == Math.max(cy1Arr[idx], qcy1))){
                        T obj = (T)items[idx];
                        if(obj != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y && out.get(obj)){
                            return obj;
                        }
                    }
                    node = nNext[node];
                }
            }
        }
        return null;
    }

    @Override
    public boolean any(float x, float y, float width, float height){
        if(totalObjects == 0) return false;
        float qx2 = x + width, qy2 = y + height;

        Object[] items = this.objItems;
        float[] minX = this.objMinX, minY = this.objMinY, maxX = this.objMaxX, maxY = this.objMaxY;

        for(int i = 0, ln = largeCount; i < ln; i++){
            int idx = largeObjs[i];
            if(items[idx] != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y){
                return true;
            }
        }

        int qcx1 = clampX(x), qcx2 = clampX(qx2);
        int qcy1 = clampY(y), qcy2 = clampY(qy2);
        if(qcx2 < qcx1 || qcy2 < qcy1) return false;

        int[] heads = this.cellHead, nObj = this.nodeObj, nNext = this.nodeNext;
        int[] cx1Arr = this.objCx1, cy1Arr = this.objCy1;
        int w = this.cols;

        for(int cy = qcy1; cy <= qcy2; cy++){
            int rowBase = cy * w;
            for(int cx = qcx1; cx <= qcx2; cx++){
                int node = heads[rowBase + cx];
                while(node != -1){
                    int idx = nObj[node];
                    int c1 = cx1Arr[idx];
                    if(c1 < 0 || (cx == Math.max(c1, qcx1) && cy == Math.max(cy1Arr[idx], qcy1))){
                        if(items[idx] != null && minX[idx] < qx2 && maxX[idx] > x && minY[idx] < qy2 && maxY[idx] > y){
                            return true;
                        }
                    }
                    node = nNext[node];
                }
            }
        }
        return false;
    }

    @Override
    public void getObjects(Seq<T> out){
        Object[] items = this.objItems;
        for(int i = 0, n = objCount; i < n; i++){
            T obj = (T)items[i];
            if(obj != null){
                out.add(obj);
            }
        }
    }
}
