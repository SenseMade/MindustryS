package mindustry.ui.sidebar;

import arc.scene.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;

import java.lang.reflect.*;

/**
 * In-place, non-destructive responsive table reflow engine for docked third-party mod HUD panels.
 * <ul>
 *   <li>Never reparents widgets and never injects new {@link ScrollPane} wrappers.</li>
 *   <li>Adjusts only row-break metadata ({@code endRow}, {@code column}, {@code row}, {@code columns}, {@code rows})
 *       on wide horizontal strips (1-row toolbars / side-by-side sections) and strict uniform multi-row tile grids
 *       (e.g. 9-column emoji or 4-column core item grids), while leaving heterogeneous forms and spanned layouts intact.</li>
 *   <li>Clamps oversized fixed cell width constraints (including wide list-mode buttons) to the drawer width,
 *       and relaxes height caps on non-scrolling containers — AND on inner {@link ScrollPane}s that were NOT
 *       overflowing before reflow (e.g. MI2U CoreInfo items) — so reflowing taller simply expands vertically instead
 *       of creating a cramped scroll box.</li>
 *   <li>For solo tall tabs that already own a scrolling list (e.g. MI2U Emojis / WaveInfo), optionally expands that
 *       scroll container to use the full sidebar drawer height, restoring every original value losslessly on Undock.</li>
 * </ul>
 */
public final class ModHudReflow{
    private static final float CELL_UNSET = Float.NEGATIVE_INFINITY;

    private static final Field fTableColumns;
    private static final Field fTableRows;
    private static final Field fTableImplicitEndRow;
    private static final Field fCellEndRow;
    private static final Field fCellColumn;
    private static final Field fCellRow;
    private static final Field fCellColspan;
    private static final Field fCellPadLeft;
    private static final Field fCellPadRight;
    private static final Field fCellMinWidth;
    private static final Field fCellMaxWidth;
    private static final Field fCellMinHeight;
    private static final Field fCellMaxHeight;
    private static final Field fLabelWrap;
    private static final Field fLabelEllipsis;
    private static final boolean reflectionReady;

    static{
        Field tc = null, tr = null, ti = null;
        Field ce = null, cc = null, cr = null, cs = null, cpl = null, cpr = null;
        Field cminw = null, cmaxw = null, cminh = null, cmaxh = null, lw = null, le = null;
        boolean ok = false;
        try{
            tc = Table.class.getDeclaredField("columns");
            tr = Table.class.getDeclaredField("rows");
            ti = Table.class.getDeclaredField("implicitEndRow");
            ce = Cell.class.getDeclaredField("endRow");
            cc = Cell.class.getDeclaredField("column");
            cr = Cell.class.getDeclaredField("row");
            cs = Cell.class.getDeclaredField("colspan");
            cpl = Cell.class.getDeclaredField("padLeft");
            cpr = Cell.class.getDeclaredField("padRight");
            cminw = Cell.class.getDeclaredField("minWidth");
            cmaxw = Cell.class.getDeclaredField("maxWidth");
            cminh = Cell.class.getDeclaredField("minHeight");
            cmaxh = Cell.class.getDeclaredField("maxHeight");
            lw = Label.class.getDeclaredField("wrap");
            le = Label.class.getDeclaredField("ellipsis");
            tc.setAccessible(true);
            tr.setAccessible(true);
            ti.setAccessible(true);
            ce.setAccessible(true);
            cc.setAccessible(true);
            cr.setAccessible(true);
            cs.setAccessible(true);
            cpl.setAccessible(true);
            cpr.setAccessible(true);
            cminw.setAccessible(true);
            cmaxw.setAccessible(true);
            cminh.setAccessible(true);
            cmaxh.setAccessible(true);
            lw.setAccessible(true);
            le.setAccessible(true);
            ok = true;
        }catch(Throwable t){
            Log.err("[ModHudReflow] Failed to bind Arc Table/Cell fields; falling back to scale-only fit.", t);
        }
        fTableColumns = tc;
        fTableRows = tr;
        fTableImplicitEndRow = ti;
        fCellEndRow = ce;
        fCellColumn = cc;
        fCellRow = cr;
        fCellColspan = cs;
        fCellPadLeft = cpl;
        fCellPadRight = cpr;
        fCellMinWidth = cminw;
        fCellMaxWidth = cmaxw;
        fCellMinHeight = cminh;
        fCellMaxHeight = cmaxh;
        fLabelWrap = lw;
        fLabelEllipsis = le;
        reflectionReady = ok;
    }

    /** Diagnostic stats from the most recent reflow pass (useful for tests & live verification). */
    public static final class ReflowStats{
        public int tablesInspected;
        public int tablesReflowed;
        public int containerCellsClamped;
        public int containerHeightsRelaxed;
        public int scrollHeightsExpanded;
        public int labelsWrapped;
        public float lastAvailWidth;

        void reset(float availW){
            tablesInspected = 0;
            tablesReflowed = 0;
            containerCellsClamped = 0;
            containerHeightsRelaxed = 0;
            scrollHeightsExpanded = 0;
            labelsWrapped = 0;
            lastAvailWidth = availW;
        }
    }

    private static final class SavedTable{
        int cellCount;
        int identityHash;
        boolean[] origEndRows;
        int[] origColspans;
        float[] origMinWidths;
        float[] origMaxWidths;
        boolean[] widthClamped;
        float[] origMinHeights;
        float[] origMaxHeights;
        boolean[] heightRelaxed;
        boolean[] origScrollOverflowed;
        float[] appliedMinWidths;
        float[] appliedMaxWidths;
        float[] appliedMinHeights;
        float[] appliedMaxHeights;
        float lastAppliedWidth;
        int appliedEndRowHash;
        int lastWidthSig;
        boolean reflowed;
    }

    private final ObjectMap<Table, SavedTable> savedTables = new ObjectMap<>();
    private final ObjectMap<Label, Boolean> savedLabelWraps = new ObjectMap<>();
    private final ObjectSet<Table> visitedTables = new ObjectSet<>();
    private final ObjectSet<Label> visitedLabels = new ObjectSet<>();
    private final Seq<Table> pruneTables = new Seq<>();
    private final Seq<Label> pruneLabels = new Seq<>();
    private final ReflowStats stats = new ReflowStats();

    public static boolean isAvailable(){
        return reflectionReady;
    }

    public ReflowStats stats(){
        return stats;
    }

    /** Synchronizes in-place responsive reflow across {@code root} for {@code availWidth} (in pixels). */
    public boolean sync(@Nullable Element root, float availWidth){
        return sync(root, availWidth, 0f);
    }

    /**
     * Synchronizes in-place responsive reflow across {@code root} for {@code availWidth} (in pixels),
     * optionally expanding an already-scrolling solo panel's primary scroll container to fill {@code soloFillHeight}.
     */
    public boolean sync(@Nullable Element root, float availWidth, float soloFillHeight){
        if(!reflectionReady || root == null || availWidth < Scl.scl(60f)) return false;
        stats.reset(availWidth);
        visitedTables.clear();
        visitedLabels.clear();

        boolean changed = walkElement(root, availWidth, 0);

        if(soloFillHeight > Scl.scl(180f)){
            changed |= expandPrimaryScrollForSoloTab(root, soloFillHeight);
        }

        pruneUnvisited();
        return changed;
    }

    /** Restores every modified {@link Table}, cell constraint, and {@link Label} back to its exact original layout. */
    public void restoreAll(){
        if(!reflectionReady){
            savedTables.clear();
            savedLabelWraps.clear();
            return;
        }
        for(var entry : savedTables.entries()){
            Table tbl = entry.key;
            SavedTable saved = entry.value;
            if(tbl == null || saved == null) continue;
            @SuppressWarnings("rawtypes")
            Seq<Cell> cells = tbl.getCells();
            if(cells.size == saved.cellCount && computeIdentityHash(cells) == saved.identityHash){
                restoreCellConstraints(cells, saved);
                applyLayout(tbl, cells, saved.origEndRows, saved.origColspans);
                tbl.invalidateHierarchy();
            }
        }
        savedTables.clear();

        for(var entry : savedLabelWraps.entries()){
            Label lbl = entry.key;
            Boolean origWrap = entry.value;
            if(lbl != null && origWrap != null){
                lbl.setWrap(origWrap);
                lbl.invalidateHierarchy();
            }
        }
        savedLabelWraps.clear();
    }

    private void pruneUnvisited(){
        if(savedTables.size > visitedTables.size){
            pruneTables.clear();
            for(Table t : savedTables.keys()){
                if(!visitedTables.contains(t)) pruneTables.add(t);
            }
            for(int i = 0; i < pruneTables.size; i++){
                savedTables.remove(pruneTables.get(i));
            }
        }
        if(savedLabelWraps.size > visitedLabels.size){
            pruneLabels.clear();
            for(Label l : savedLabelWraps.keys()){
                if(!visitedLabels.contains(l)) pruneLabels.add(l);
            }
            for(int i = 0; i < pruneLabels.size; i++){
                savedLabelWraps.remove(pruneLabels.get(i));
            }
        }
    }

    private boolean walkElement(@Nullable Element el, float availWidth, int depth){
        if(el == null || depth > 10) return false;
        if(el instanceof Button) return false;

        boolean changed = false;
        if(el instanceof Table tbl){
            changed |= processTable(tbl, availWidth, depth);
        }else if(el instanceof ScrollPane sp){
            // Never wrap/narrow a horizontal-only ScrollPane (would grow vertically and clip!).
            if(!sp.isScrollingDisabledX() && sp.isScrollingDisabledY()){
                return false;
            }
            Element widget = sp.getWidget();
            if(widget != null){
                float barReserve = computeScrollPaneInsetWidth(sp);
                float innerW = Math.max(Scl.scl(60f), availWidth - barReserve);
                changed |= walkElement(widget, innerW, depth + 1);
            }
        }else if(el instanceof Group g){
            SnapshotSeq<Element> kids = g.getChildren();
            for(int i = 0; i < kids.size; i++){
                changed |= walkElement(kids.get(i), availWidth, depth + 1);
            }
        }
        return changed;
    }

    private static float computeScrollPaneInsetWidth(ScrollPane sp){
        float inset = 0f;
        ScrollPane.ScrollPaneStyle st = sp.getStyle();
        if(st != null){
            if(st.background != null){
                inset += st.background.getLeftWidth() + st.background.getRightWidth();
            }
            if(!sp.isScrollingDisabledY()){
                float vBar = 0f;
                if(st.vScroll != null) vBar = Math.max(vBar, st.vScroll.getMinWidth());
                if(st.vScrollKnob != null) vBar = Math.max(vBar, st.vScrollKnob.getMinWidth());
                if(vBar > 0f) inset += vBar + Scl.scl(2f);
            }
        }
        return Math.min(inset, Scl.scl(18f));
    }

    @SuppressWarnings("rawtypes")
    private boolean processTable(Table tbl, float availWidth, int depth){
        stats.tablesInspected++;
        visitedTables.add(tbl);
        Seq<Cell> cells = tbl.getCells();
        float marginX = tbl.getMarginLeft() + tbl.getMarginRight();
        float innerBudget = Math.max(Scl.scl(60f), availWidth - marginX);

        boolean changed = false;

        if(cells.size >= 1){
            int idHash = computeIdentityHash(cells);
            int curEndHash = computeNormalizedEndRowHash(cells);
            SavedTable saved = savedTables.get(tbl);

            boolean structureChanged = saved == null
                || saved.cellCount != cells.size
                || saved.identityHash != idHash
                || constraintsExternallyReset(cells, saved);

            if(structureChanged){
                saved = captureOriginal(cells, idHash);
                savedTables.put(tbl, saved);
            }

            int widthSig = computeCellWidthSignature(cells);
            boolean widthChanged = Math.abs(innerBudget - saved.lastAppliedWidth) > 2f;
            boolean needsRecompute = structureChanged
                || widthChanged
                || curEndHash != saved.appliedEndRowHash
                || widthSig != saved.lastWidthSig;

            if(needsRecompute){
                changed |= clampOversizedCells(tbl, cells, saved, innerBudget);
                if(cells.size >= 2){
                    changed |= reflowSingleTable(tbl, cells, saved, innerBudget);
                }else{
                    saved.lastAppliedWidth = innerBudget;
                    saved.appliedEndRowHash = computeNormalizedEndRowHash(cells);
                }
                saved.lastWidthSig = computeCellWidthSignature(cells);
                snapshotAppliedConstraints(cells, saved);
            }else{
                if(saved.reflowed) stats.tablesReflowed++;
                for(int i = 0; i < saved.widthClamped.length; i++){
                    if(saved.widthClamped[i]) stats.containerCellsClamped++;
                }
            }
        }

        // Top-down recursion: compute per-cell width budgets accounting for sibling columns & explicit maxWidth.
        float[] childBudgets = computeChildBudgets(cells, innerBudget);
        boolean anyChildChanged = false;
        for(int i = 0; i < cells.size; i++){
            Cell c = cells.get(i);
            Element child = c.get();
            if(child == null) continue;
            float budget = childBudgets[i];
            if(child instanceof Label lbl){
                visitedLabels.add(lbl);
                anyChildChanged |= maybeWrapWideLabel(tbl, c, lbl, budget, savedTables.get(tbl), i);
            }else{
                anyChildChanged |= walkElement(child, budget, depth + 1);
            }
        }
        changed |= anyChildChanged;

        // Bottom-up height relaxation:
        // Only relax height caps on containers (Table or ScrollPane) that actually contain a reflowed Table
        // whose rows wrapped taller — never touch fixed-size icon Stacks (e.g. CoreInfo's 32x32 unit/core badges)!
        SavedTable savedAfter = savedTables.get(tbl);
        if(savedAfter != null && cells.size == savedAfter.cellCount){
            boolean hChanged = relaxPostReflowHeights(tbl, cells, savedAfter);
            if(hChanged){
                snapshotAppliedConstraints(cells, savedAfter);
                changed = true;
            }
        }
        return changed;
    }

    @SuppressWarnings("rawtypes")
    private static float[] computeChildBudgets(Seq<Cell> cells, float innerBudget){
        int n = cells.size;
        float[] out = new float[n];
        if(n == 0) return out;

        // Group cells by current row so multi-column rows subtract sibling widths cleanly.
        int rowStart = 0;
        for(int i = 0; i < n; i++){
            boolean end = (i == n - 1) || getCellEndRow(cells.get(i));
            if(end){
                int rowCount = i - rowStart + 1;
                if(rowCount == 1){
                    Cell c = cells.get(rowStart);
                    float padX = getCellPadX(c);
                    float b = Math.max(Scl.scl(60f), innerBudget - padX);
                    float maxW = getCellMaxWidth(c);
                    if(isSet(maxW) && maxW > Scl.scl(40f)) b = Math.min(b, maxW);
                    out[rowStart] = b;
                }else{
                    float[] widths = new float[rowCount];
                    float total = 0f;
                    for(int k = 0; k < rowCount; k++){
                        widths[k] = measureCellWidth(cells.get(rowStart + k));
                        total += widths[k];
                    }
                    for(int k = 0; k < rowCount; k++){
                        Cell c = cells.get(rowStart + k);
                        float padX = getCellPadX(c);
                        float others = total - widths[k];
                        float avail = Math.max(Scl.scl(60f), innerBudget - others - padX);
                        float maxW = getCellMaxWidth(c);
                        if(isSet(maxW) && maxW > Scl.scl(40f)) avail = Math.min(avail, maxW);
                        out[rowStart + k] = avail;
                    }
                }
                rowStart = i + 1;
            }
        }
        return out;
    }

    /**
     * Releases fixed height caps after reflow when:
     * <ul>
     *   <li>A non-scrolling container grew taller after its children wrapped, OR</li>
     *   <li>A {@link ScrollPane} cell was NOT overflowing before reflow (e.g. MI2U CoreInfo items at 4 cols)
     *       and only started overflowing because reflow wrapped it into more rows.</li>
     * </ul>
     */
    @SuppressWarnings("rawtypes")
    private boolean relaxPostReflowHeights(Table tbl, Seq<Cell> cells, SavedTable saved){
        boolean changed = false;
        for(int i = 0; i < cells.size; i++){
            Cell c = cells.get(i);
            Element el = c.get();
            // Only relax Table or ScrollPane containers — never icon Stacks or fixed-size leaf widgets!
            boolean isScroll = el instanceof ScrollPane;
            boolean isTable = el instanceof Table && !(el instanceof Button);
            if(!isScroll && !isTable) continue;

            float origMaxH = saved.origMaxHeights[i];
            if(!isSet(origMaxH) || origMaxH <= 0f) continue;

            boolean hasNestedScroll = isTable && containsScrollPane(el, 0);
            if(!containsReflowedTable(el, 0)) continue;

            if(isScroll){
                // If this ScrollPane ALREADY overflowed before reflow (e.g. Emojis, WaveInfo), keep it scrolling!
                if(saved.origScrollOverflowed[i]) continue;
                ScrollPane sp = (ScrollPane)el;
                Element widget = sp.getWidget();
                if(widget == null) continue;

                float natH = widget.getPrefHeight() + computeScrollPaneInsetHeight(sp);
                boolean needsGrow = natH > origMaxH + Scl.scl(1f);
                if(needsGrow){
                    float curMaxH = getCellMaxHeight(c);
                    if(isSet(curMaxH)){
                        float nextMin = isSet(saved.origMinHeights[i]) && Math.abs(saved.origMinHeights[i] - origMaxH) < 1f
                            ? CELL_UNSET : saved.origMinHeights[i];
                        setCellMinMaxHeight(c, nextMin, CELL_UNSET);
                        sp.setScrollY(0f);
                        sp.updateVisualScroll();
                        sp.invalidateHierarchy();
                        tbl.invalidateHierarchy();
                        changed = true;
                    }
                    saved.heightRelaxed[i] = true;
                    stats.containerHeightsRelaxed++;
                }else if(saved.heightRelaxed[i]){
                    setCellMinMaxHeight(c, saved.origMinHeights[i], origMaxH);
                    saved.heightRelaxed[i] = false;
                    tbl.invalidateHierarchy();
                    changed = true;
                }
            }else if(!hasNestedScroll){
                float natH = el.getPrefHeight();
                boolean needsGrow = natH > origMaxH + Scl.scl(1f);
                if(needsGrow){
                    float curMaxH = getCellMaxHeight(c);
                    if(isSet(curMaxH)){
                        float nextMin = isSet(saved.origMinHeights[i]) && Math.abs(saved.origMinHeights[i] - origMaxH) < 1f
                            ? CELL_UNSET : saved.origMinHeights[i];
                        setCellMinMaxHeight(c, nextMin, CELL_UNSET);
                        tbl.invalidateHierarchy();
                        changed = true;
                    }
                    saved.heightRelaxed[i] = true;
                    stats.containerHeightsRelaxed++;
                }else if(saved.heightRelaxed[i]){
                    setCellMinMaxHeight(c, saved.origMinHeights[i], origMaxH);
                    saved.heightRelaxed[i] = false;
                    tbl.invalidateHierarchy();
                    changed = true;
                }
            }
        }
        return changed;
    }

    /**
     * When a solo tall mod panel ALREADY owns an overflowing {@link ScrollPane} (like MI2U Emojis or WaveInfo),
     * smoothly expands its height constraint so it fills the sidebar drawer instead of leaving empty void underneath.
     */
    @SuppressWarnings("rawtypes")
    private boolean expandPrimaryScrollForSoloTab(Element root, float soloFillHeight){
        float curRootH = root.getPrefHeight() > 1f ? root.getPrefHeight() : root.getHeight();
        float deltaNeeded = soloFillHeight - curRootH;
        if(deltaNeeded < Scl.scl(20f) && stats.scrollHeightsExpanded == 0) return false;

        // Find the primary already-overflowing scroll cell; skip expansion if multiple independent scroll panes compete
        Table bestTable = null;
        int bestIdx = -1;
        float bestOrigH = -1f;
        int overflowingScrollCount = 0;

        for(var entry : savedTables.entries()){
            Table tbl = entry.key;
            SavedTable saved = entry.value;
            if(!visitedTables.contains(tbl) || saved == null) continue;
            Seq<Cell> cells = tbl.getCells();
            if(cells.size != saved.cellCount) continue;
            for(int i = 0; i < cells.size; i++){
                if(!saved.origScrollOverflowed[i]) continue;
                float origMaxH = saved.origMaxHeights[i];
                if(!isSet(origMaxH) || origMaxH <= 0f) continue;
                overflowingScrollCount++;
                if(origMaxH > bestOrigH){
                    bestOrigH = origMaxH;
                    bestTable = tbl;
                    bestIdx = i;
                }
            }
        }

        if(bestTable == null || bestIdx < 0 || overflowingScrollCount > 1) return false;
        SavedTable saved = savedTables.get(bestTable);
        Cell c = bestTable.getCells().get(bestIdx);
        float curCellH = isSet(getCellMaxHeight(c)) ? getCellMaxHeight(c) : bestOrigH;
        float siblingH = Math.max(0f, curRootH - curCellH);
        float maxSafeTarget = Math.max(bestOrigH, soloFillHeight - siblingH);
        float targetH = Math.min(maxSafeTarget, Math.max(bestOrigH, curCellH + deltaNeeded));

        if(targetH > bestOrigH + Scl.scl(12f)){
            float curMinH = getCellMinHeight(c);
            float curMaxH = getCellMaxHeight(c);
            if(Math.abs(curMaxH - targetH) > Scl.scl(3f) || (isSet(saved.origMinHeights[bestIdx]) && Math.abs(curMinH - targetH) > Scl.scl(3f))){
                float newMinH = isSet(saved.origMinHeights[bestIdx]) ? targetH : saved.origMinHeights[bestIdx];
                setCellMinMaxHeight(c, newMinH, targetH);
                saved.heightRelaxed[bestIdx] = true;
                snapshotAppliedConstraints(bestTable.getCells(), saved);
                bestTable.invalidateHierarchy();
                stats.scrollHeightsExpanded++;
                return true;
            }
            stats.scrollHeightsExpanded++;
        }
        return false;
    }

    private static float computeScrollPaneInsetHeight(ScrollPane sp){
        float inset = 0f;
        ScrollPane.ScrollPaneStyle st = sp.getStyle();
        if(st != null && st.background != null){
            inset += st.background.getTopHeight() + st.background.getBottomHeight();
        }
        return inset;
    }

    private boolean containsReflowedTable(@Nullable Element el, int depth){
        if(el == null || depth > 8) return false;
        if(el instanceof Table t){
            SavedTable st = savedTables.get(t);
            if(st != null && st.reflowed) return true;
        }
        if(el instanceof ScrollPane sp){
            return containsReflowedTable(sp.getWidget(), depth + 1);
        }
        if(el instanceof Group g){
            SnapshotSeq<Element> kids = g.getChildren();
            for(int i = 0; i < kids.size; i++){
                if(containsReflowedTable(kids.get(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static boolean containsScrollPane(@Nullable Element el, int depth){
        if(el == null || depth > 8) return false;
        if(el instanceof ScrollPane) return true;
        if(el instanceof Group g){
            SnapshotSeq<Element> kids = g.getChildren();
            for(int i = 0; i < kids.size; i++){
                if(containsScrollPane(kids.get(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static float measureInnerScrollContentHeight(@Nullable Element el, int depth){
        if(el == null || depth > 8) return 0f;
        if(el instanceof ScrollPane sp){
            Element w = sp.getWidget();
            return (w != null ? w.getPrefHeight() : 0f) + computeScrollPaneInsetHeight(sp);
        }
        if(el instanceof Table tbl){
            float sum = tbl.getMarginTop() + tbl.getMarginBottom();
            @SuppressWarnings("rawtypes")
            Seq<Cell> cells = tbl.getCells();
            float rowMax = 0f;
            for(int i = 0; i < cells.size; i++){
                Cell c = cells.get(i);
                Element child = c.get();
                float ch = child != null
                    ? (containsScrollPane(child, depth + 1) ? measureInnerScrollContentHeight(child, depth + 1) : Math.max(child.getPrefHeight(), child.getHeight()))
                    : 0f;
                if(ch > rowMax) rowMax = ch;
                if(i == cells.size - 1 || getCellEndRow(c)){
                    sum += rowMax;
                    rowMax = 0f;
                }
            }
            return sum;
        }
        if(el instanceof Group g){
            float max = 0f;
            SnapshotSeq<Element> kids = g.getChildren();
            for(int i = 0; i < kids.size; i++){
                float h = measureInnerScrollContentHeight(kids.get(i), depth + 1);
                if(h > max) max = h;
            }
            return max;
        }
        return 0f;
    }

    /**
     * Clamps explicit fixed cell widths that exceed the drawer width — both on container cells
     * (e.g. {@code cont.table(...).width(372f)}) and on oversized wide {@link Button}/{@link Label} rows
     * (e.g. MI2U EmojiMindow List Mode's {@code width(320f)} buttons inside a horizontal-scroll-disabled pane).
     */
    @SuppressWarnings("rawtypes")
    private boolean clampOversizedCells(Table tbl, Seq<Cell> cells, SavedTable saved, float innerBudget){
        boolean changed = false;
        int n = cells.size;

        // Track sibling widths on the same row so wide buttons inside [WideButton(320)][Icon(40)] leave room for Icon!
        int rowStart = 0;
        for(int i = 0; i < n; i++){
            boolean end = (i == n - 1) || saved.origEndRows[i];
            if(end){
                int rowLen = i - rowStart + 1;
                float nonWideSiblings = 0f;
                int wideCount = 0;
                for(int k = rowStart; k <= i; k++){
                    float om = saved.origMinWidths[k];
                    if(isSet(om) && om > innerBudget * 0.55f){
                        wideCount++;
                    }else{
                        nonWideSiblings += measureCellWidth(cells.get(k));
                    }
                }

                for(int k = rowStart; k <= i; k++){
                    Cell c = cells.get(k);
                    Element el = c.get();
                    boolean clampable = el instanceof Group || el instanceof Label || el instanceof TextField;
                    if(!clampable) continue;

                    float padX = getCellPadX(c);
                    float origMin = saved.origMinWidths[k];
                    float origMax = saved.origMaxWidths[k];
                    float rowAvail = (rowLen > 1 && wideCount == 1 && isSet(origMin) && origMin > innerBudget * 0.55f)
                        ? Math.max(Scl.scl(60f), innerBudget - nonWideSiblings - padX)
                        : Math.max(Scl.scl(60f), innerBudget - padX);

                    boolean needsClamp = isSet(origMin) && origMin > rowAvail + Scl.scl(2f);
                    if(needsClamp){
                        float curMin = getCellMinWidth(c);
                        float curMax = getCellMaxWidth(c);
                        float targetMax = isSet(origMax) ? Math.min(origMax, rowAvail) : rowAvail;
                        if(!approxEqual(curMin, rowAvail) || !approxEqual(curMax, targetMax)){
                            setCellMinMaxWidth(c, rowAvail, targetMax);
                            tbl.invalidateHierarchy();
                            changed = true;
                        }
                        saved.widthClamped[k] = true;
                        stats.containerCellsClamped++;
                    }else if(saved.widthClamped[k]){
                        setCellMinMaxWidth(c, origMin, origMax);
                        saved.widthClamped[k] = false;
                        tbl.invalidateHierarchy();
                        changed = true;
                    }
                }
                rowStart = i + 1;
            }
        }
        return changed;
    }

    @SuppressWarnings("rawtypes")
    private boolean maybeWrapWideLabel(Table tbl, Cell c, Label lbl, float cellBudget, @Nullable SavedTable saved, int idx){
        try{
            if(fLabelEllipsis != null && fLabelEllipsis.get(lbl) != null) return false;
            if(fLabelWrap != null && fLabelWrap.getBoolean(lbl)) return false;
        }catch(Throwable ignored){
            return false;
        }
        float prefW = lbl.getPrefWidth();
        if(prefW <= cellBudget + Scl.scl(6f)) return false;
        CharSequence txt = lbl.getText();
        // Gate primarily on measured pixel overflow (CJK strings of 4-13 chars can easily overflow a 300dp drawer)
        if(txt == null || txt.length() < 4) return false;

        if(!savedLabelWraps.containsKey(lbl)){
            savedLabelWraps.put(lbl, false);
        }
        // Constrain cell width explicitly so Arc's wrapped Label (whose getPrefWidth() returns 0) never collapses the Table!
        if(saved != null && idx < saved.widthClamped.length){
            float targetW = Math.max(Scl.scl(60f), cellBudget);
            setCellMinMaxWidth(c, targetW, targetW);
            saved.widthClamped[idx] = true;
            snapshotAppliedConstraints(tbl.getCells(), saved);
        }
        lbl.setWrap(true);
        lbl.invalidateHierarchy();
        tbl.invalidateHierarchy();
        stats.labelsWrapped++;
        return true;
    }

    @SuppressWarnings("rawtypes")
    private boolean reflowSingleTable(Table tbl, Seq<Cell> cells, SavedTable saved, float innerBudget){
        int n = cells.size;
        boolean[] origEnd = saved.origEndRows;
        int[] origSpan = saved.origColspans;

        float[] cellWidths = new float[n];
        boolean hasMultiColspan = false;
        int origRowCount = 0;
        int col = 0;
        int maxCols = 0;

        for(int i = 0; i < n; i++){
            Cell c = cells.get(i);
            if(origSpan[i] > 1) hasMultiColspan = true;
            cellWidths[i] = measureCellWidth(c);
            col++;
            boolean end = (i == n - 1) || origEnd[i];
            if(end){
                if(col > maxCols) maxCols = col;
                col = 0;
                origRowCount++;
            }
        }

        // True 2D column-aligned width (sum of per-column maxima, matching Arc's Table.computeSize).
        float actualOrigWidth = computeColumnAlignedWidth(cellWidths, origEnd, maxCols);

        boolean[] targetEnd = origEnd;
        boolean didReflow = false;

        if(!hasMultiColspan && actualOrigWidth > innerBudget + Scl.scl(2f)){
            if(origRowCount == 1){
                // Case A: Single-row horizontal strip / toolbar -> 2D column-aware line pack!
                targetEnd = packStripToWidth2D(cellWidths, innerBudget);
                didReflow = !sameBoolArray(targetEnd, origEnd);
            }else{
                // Case B: Strict uniform multi-row tile grid -> integer column reduction (K -> K')!
                int origGridCols = detectUniformGridColumns(cells, cellWidths, origEnd, origRowCount);
                if(origGridCols >= 2){
                    float maxTileW = 0f;
                    for(int i = 0; i < n; i++){
                        if(cellWidths[i] > maxTileW) maxTileW = cellWidths[i];
                    }
                    int targetCols = Math.max(1, (int)Math.floor((innerBudget + Scl.scl(1f)) / Math.max(1f, maxTileW)));
                    if(targetCols < origGridCols){
                        targetEnd = buildFixedColumnEnds(n, targetCols);
                        didReflow = !sameBoolArray(targetEnd, origEnd);
                    }
                }
            }
        }

        int desiredHash = computeBoolArrayHash(targetEnd);
        int currentHash = computeNormalizedEndRowHash(cells);

        saved.lastAppliedWidth = innerBudget;
        saved.appliedEndRowHash = desiredHash;
        saved.reflowed = didReflow;
        if(didReflow) stats.tablesReflowed++;

        if(desiredHash != currentHash){
            applyLayout(tbl, cells, targetEnd, origSpan);
            tbl.invalidateHierarchy();
            return true;
        }
        return false;
    }

    private static float computeColumnAlignedWidth(float[] cellWidths, boolean[] ends, int maxCols){
        if(maxCols <= 0) return 0f;
        float[] colMax = new float[maxCols];
        int c = 0;
        for(int i = 0; i < cellWidths.length; i++){
            if(c < maxCols && cellWidths[i] > colMax[c]){
                colMax[c] = cellWidths[i];
            }
            c++;
            if(i == cellWidths.length - 1 || ends[i]){
                c = 0;
            }
        }
        float sum = 0f;
        for(int i = 0; i < maxCols; i++) sum += colMax[i];
        return sum;
    }

    private static boolean[] packStripToWidth2D(float[] cellWidths, float budget){
        int n = cellWidths.length;
        boolean[] out = new boolean[n];
        float[] colMax = new float[n];
        int curCol = 0;
        int maxColsUsed = 0;

        for(int i = 0; i < n; i++){
            float cw = cellWidths[i];
            if(curCol > 0){
                // Check what total 2D column-aligned width would become if we placed cell i at curCol
                float oldCol = colMax[curCol];
                float newCol = Math.max(oldCol, cw);
                float projected = 0f;
                int lim = Math.max(maxColsUsed, curCol + 1);
                for(int k = 0; k < lim; k++){
                    projected += (k == curCol ? newCol : colMax[k]);
                }
                if(projected > budget + Scl.scl(1f)){
                    out[i - 1] = true;
                    curCol = 0;
                }
            }
            if(cw > colMax[curCol]) colMax[curCol] = cw;
            curCol++;
            if(curCol > maxColsUsed) maxColsUsed = curCol;
        }
        out[n - 1] = true;
        return out;
    }

    private static boolean[] buildFixedColumnEnds(int n, int cols){
        boolean[] out = new boolean[n];
        for(int i = 0; i < n; i++){
            if((i + 1) % cols == 0 || i == n - 1){
                out[i] = true;
            }
        }
        return out;
    }

    /**
     * Strictly detects uniform multi-row tile grids (e.g. NxM icon/emoji/item buttons or Stack badges).
     * Requires >= 2 rows, identical column count K >= 2 across all full rows (last row <= K),
     * zero empty spacer cells, and consistent widget kind + width ratios.
     * Returns K if uniform, or -1 otherwise.
     */
    @SuppressWarnings("rawtypes")
    private static int detectUniformGridColumns(Seq<Cell> cells, float[] cellWidths, boolean[] origEnd, int origRowCount){
        int n = cells.size;
        if(origRowCount < 2 || n < 4) return -1;

        // Verify uniform row column count K across all non-final rows (and last row <= K)
        int expectedCols = -1;
        int curCols = 0;
        int rowIdx = 0;
        for(int i = 0; i < n; i++){
            curCols++;
            if(i == n - 1 || origEnd[i]){
                if(rowIdx < origRowCount - 1){
                    if(expectedCols == -1) expectedCols = curCols;
                    else if(curCols != expectedCols) return -1;
                }else{
                    if(curCols > expectedCols) return -1;
                }
                curCols = 0;
                rowIdx++;
            }
        }
        if(expectedCols < 2) return -1;

        int primaryKind = -1;
        int matchingKind = 0;
        float minW = Float.POSITIVE_INFINITY;
        float maxW = 0f;

        for(int i = 0; i < n; i++){
            Element el = cells.get(i).get();
            if(el == null) return -1; // Reject tables with empty spacer cells
            if(el instanceof Slider || el instanceof TextField || el instanceof ScrollPane){
                return -1;
            }
            int kind = tileKind(el);
            if(kind < 0) return -1;
            if(primaryKind == -1) primaryKind = kind;
            if(kind == primaryKind) matchingKind++;

            float cw = cellWidths[i];
            if(cw > 1f){
                if(cw < minW) minW = cw;
                if(cw > maxW) maxW = cw;
            }
        }

        if(matchingKind * 100 < n * 85) return -1;
        if(minW < Float.POSITIVE_INFINITY && maxW > Math.max(minW * 2.2f, Scl.scl(72f))){
            return -1;
        }
        return expectedCols;
    }

    private static int tileKind(Element el){
        if(el instanceof Button) return 1;
        if(el instanceof Stack) return 2;
        if(el instanceof Image) return 3;
        if(el instanceof Table) return 4;
        return -1;
    }

    @SuppressWarnings("rawtypes")
    private static float measureCellWidth(Cell c){
        Element el = c.get();
        float padX = getCellPadX(c);
        float cmin = getCellMinWidth(c);
        float cmax = getCellMaxWidth(c);
        float cw = isSet(cmin) ? Math.max(0f, cmin) : 0f;
        if(el != null){
            boolean isWrappedLabel = false;
            if(el instanceof Label && fLabelWrap != null){
                try{ isWrappedLabel = fLabelWrap.getBoolean(el); }catch(Throwable ignored){}
            }
            float epw = el.getPrefWidth();
            float ew = epw > 1f ? epw : (isWrappedLabel ? 0f : el.getWidth());
            if(ew > cw) cw = ew;
        }
        if(isSet(cmax) && cmax > 0f && cw > cmax){
            cw = cmax;
        }
        if(el == null && cw <= 1f) return padX;
        return Math.max(0f, cw) + Math.max(0f, padX);
    }

    @SuppressWarnings("rawtypes")
    private static SavedTable captureOriginal(Seq<Cell> cells, int idHash){
        int n = cells.size;
        SavedTable st = new SavedTable();
        st.cellCount = n;
        st.identityHash = idHash;
        st.origEndRows = new boolean[n];
        st.origColspans = new int[n];
        st.origMinWidths = new float[n];
        st.origMaxWidths = new float[n];
        st.widthClamped = new boolean[n];
        st.origMinHeights = new float[n];
        st.origMaxHeights = new float[n];
        st.heightRelaxed = new boolean[n];
        st.origScrollOverflowed = new boolean[n];
        st.appliedMinWidths = new float[n];
        st.appliedMaxWidths = new float[n];
        st.appliedMinHeights = new float[n];
        st.appliedMaxHeights = new float[n];

        for(int i = 0; i < n; i++){
            Cell c = cells.get(i);
            // Normalize final cell's endRow to true so tables built without trailing .row() never thrash!
            st.origEndRows[i] = (i == n - 1) || getCellEndRow(c);
            st.origColspans[i] = Math.max(1, getCellColspan(c));
            st.origMinWidths[i] = getCellMinWidth(c);
            st.origMaxWidths[i] = getCellMaxWidth(c);
            st.origMinHeights[i] = getCellMinHeight(c);
            st.origMaxHeights[i] = getCellMaxHeight(c);
            st.appliedMinWidths[i] = st.origMinWidths[i];
            st.appliedMaxWidths[i] = st.origMaxWidths[i];
            st.appliedMinHeights[i] = st.origMinHeights[i];
            st.appliedMaxHeights[i] = st.origMaxHeights[i];

            Element el = c.get();
            float origMaxH = st.origMaxHeights[i];
            if(isSet(origMaxH) && origMaxH > 0f && el != null){
                if(el instanceof ScrollPane sp && sp.getWidget() != null){
                    float contentH = sp.getWidget().getPrefHeight() + computeScrollPaneInsetHeight(sp);
                    st.origScrollOverflowed[i] = contentH > origMaxH + Scl.scl(2f);
                }else if(containsScrollPane(el, 0)){
                    float contentH = measureInnerScrollContentHeight(el, 0);
                    st.origScrollOverflowed[i] = contentH > origMaxH + Scl.scl(2f);
                }
            }
        }
        st.lastAppliedWidth = -1f;
        st.appliedEndRowHash = computeBoolArrayHash(st.origEndRows);
        st.lastWidthSig = -1;
        return st;
    }

    @SuppressWarnings("rawtypes")
    private static boolean constraintsExternallyReset(Seq<Cell> cells, SavedTable saved){
        for(int i = 0; i < cells.size && i < saved.cellCount; i++){
            Cell c = cells.get(i);
            if(!approxEqual(getCellMinWidth(c), saved.appliedMinWidths[i])
                || !approxEqual(getCellMaxWidth(c), saved.appliedMaxWidths[i])
                || !approxEqual(getCellMinHeight(c), saved.appliedMinHeights[i])
                || !approxEqual(getCellMaxHeight(c), saved.appliedMaxHeights[i])){
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("rawtypes")
    private static void snapshotAppliedConstraints(Seq<Cell> cells, SavedTable saved){
        for(int i = 0; i < cells.size && i < saved.cellCount; i++){
            Cell c = cells.get(i);
            saved.appliedMinWidths[i] = getCellMinWidth(c);
            saved.appliedMaxWidths[i] = getCellMaxWidth(c);
            saved.appliedMinHeights[i] = getCellMinHeight(c);
            saved.appliedMaxHeights[i] = getCellMaxHeight(c);
        }
    }

    @SuppressWarnings("rawtypes")
    private static void restoreCellConstraints(Seq<Cell> cells, SavedTable saved){
        for(int i = 0; i < cells.size && i < saved.widthClamped.length; i++){
            if(saved.widthClamped[i]){
                setCellMinMaxWidth(cells.get(i), saved.origMinWidths[i], saved.origMaxWidths[i]);
                saved.widthClamped[i] = false;
            }
            if(saved.heightRelaxed[i]){
                setCellMinMaxHeight(cells.get(i), saved.origMinHeights[i], saved.origMaxHeights[i]);
                saved.heightRelaxed[i] = false;
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void applyLayout(Table tbl, Seq<Cell> cells, boolean[] endRows, int[] colspans){
        int n = cells.size;
        if(n == 0) return;
        try{
            int curCol = 0;
            int curRow = 0;
            int maxCols = 1;
            for(int i = 0; i < n; i++){
                Cell c = cells.get(i);
                int span = (colspans != null && i < colspans.length) ? Math.max(1, colspans[i]) : 1;
                boolean end = (i == n - 1) || (endRows != null && i < endRows.length && endRows[i]);

                fCellColumn.setInt(c, curCol);
                fCellRow.setInt(c, curRow);
                fCellColspan.setInt(c, span);
                fCellEndRow.setBoolean(c, end);

                curCol += span;
                if(end){
                    if(curCol > maxCols) maxCols = curCol;
                    curCol = 0;
                    curRow++;
                }
            }
            fTableColumns.setInt(tbl, maxCols);
            fTableRows.setInt(tbl, Math.max(1, curRow));
            fTableImplicitEndRow.setBoolean(tbl, false);
        }catch(Throwable t){
            Log.err("[ModHudReflow] Failed applying row-break layout.", t);
        }
    }

    private static boolean isSet(float v){
        return !Float.isNaN(v) && !Float.isInfinite(v) && v >= 0f;
    }

    private static boolean approxEqual(float a, float b){
        if(Float.isInfinite(a) && Float.isInfinite(b)) return (a < 0f) == (b < 0f);
        if(Float.isNaN(a) && Float.isNaN(b)) return true;
        if(Float.isInfinite(a) || Float.isInfinite(b) || Float.isNaN(a) || Float.isNaN(b)) return false;
        return Math.abs(a - b) <= 1f;
    }

    @SuppressWarnings("rawtypes")
    private static float getCellPadX(Cell c){
        try{
            return Math.max(0f, fCellPadLeft.getFloat(c)) + Math.max(0f, fCellPadRight.getFloat(c));
        }catch(Throwable ignored){
            return 0f;
        }
    }

    @SuppressWarnings("rawtypes")
    private static float getCellMinWidth(Cell c){
        try{
            return fCellMinWidth.getFloat(c);
        }catch(Throwable ignored){
            return CELL_UNSET;
        }
    }

    @SuppressWarnings("rawtypes")
    private static float getCellMaxWidth(Cell c){
        try{
            return fCellMaxWidth.getFloat(c);
        }catch(Throwable ignored){
            return CELL_UNSET;
        }
    }

    @SuppressWarnings("rawtypes")
    private static void setCellMinMaxWidth(Cell c, float minW, float maxW){
        try{
            fCellMinWidth.setFloat(c, minW);
            fCellMaxWidth.setFloat(c, maxW);
        }catch(Throwable ignored){
        }
    }

    @SuppressWarnings("rawtypes")
    private static float getCellMinHeight(Cell c){
        try{
            return fCellMinHeight.getFloat(c);
        }catch(Throwable ignored){
            return CELL_UNSET;
        }
    }

    @SuppressWarnings("rawtypes")
    private static float getCellMaxHeight(Cell c){
        try{
            return fCellMaxHeight.getFloat(c);
        }catch(Throwable ignored){
            return CELL_UNSET;
        }
    }

    @SuppressWarnings("rawtypes")
    private static void setCellMinMaxHeight(Cell c, float minH, float maxH){
        try{
            fCellMinHeight.setFloat(c, minH);
            fCellMaxHeight.setFloat(c, maxH);
        }catch(Throwable ignored){
        }
    }

    @SuppressWarnings("rawtypes")
    private static boolean getCellEndRow(Cell c){
        try{
            return fCellEndRow.getBoolean(c);
        }catch(Throwable ignored){
            return c.isEndRow();
        }
    }

    @SuppressWarnings("rawtypes")
    private static int getCellColspan(Cell c){
        try{
            return fCellColspan.getInt(c);
        }catch(Throwable ignored){
            return 1;
        }
    }

    @SuppressWarnings("rawtypes")
    private static int computeIdentityHash(Seq<Cell> cells){
        int h = 17;
        for(int i = 0; i < cells.size; i++){
            Cell c = cells.get(i);
            h = 31 * h + System.identityHashCode(c);
            h = 31 * h + System.identityHashCode(c.get());
        }
        return h;
    }

    @SuppressWarnings("rawtypes")
    private static int computeNormalizedEndRowHash(Seq<Cell> cells){
        int h = 1;
        int n = cells.size;
        for(int i = 0; i < n; i++){
            boolean end = (i == n - 1) || getCellEndRow(cells.get(i));
            h = 31 * h + (end ? 1231 : 1237);
        }
        return h;
    }

    @SuppressWarnings("rawtypes")
    private static int computeCellWidthSignature(Seq<Cell> cells){
        int h = 7;
        for(int i = 0; i < cells.size; i++){
            int bucket = Math.round(measureCellWidth(cells.get(i)) / 4f);
            h = 31 * h + bucket;
        }
        return h;
    }

    private static int computeBoolArrayHash(boolean[] arr){
        int h = 1;
        for(int i = 0; i < arr.length; i++){
            h = 31 * h + (arr[i] ? 1231 : 1237);
        }
        return h;
    }

    private static boolean sameBoolArray(boolean[] a, boolean[] b){
        if(a.length != b.length) return false;
        for(int i = 0; i < a.length; i++){
            if(a[i] != b[i]) return false;
        }
        return true;
    }
}
