package mindustry.ui.sidebar;

import arc.*;
import arc.input.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.game.EventType.*;
import mindustry.game.Teams.*;
import mindustry.input.*;
import mindustry.ui.*;
import mindustry.world.*;

import static mindustry.Vars.*;

/**
 * Temporary Contextual Info Tab for the Left Sidebar.
 * Automatically activates and expands when a transient inspection/planning context is active
 * (holding a schematic, drag-selecting a region, mass deconstruct / ghost rebuild selection,
 * or Alt-hover tile forensics) and collapses cleanly as soon as the context finishes.
 */
public final class TempInfoPanel{

    public enum ContextKind{
        none,
        massBreak,
        ghostRebuild,
        dragRegion,
        holdSchematic,
        tileForensics
    }

    public interface Host{
        void guardScrollFocus(ScrollPane pane);
        void onHeaderTitleChanged(String title);
    }

    private final Host host;
    private @Nullable Table contentTable;
    private @Nullable ScrollPane scrollPane;

    private ContextKind activeKind = ContextKind.none;
    private String lastSignature = "";
    private ContextKind cachedDragKind = ContextKind.none;
    private int cachedDragX1 = Integer.MIN_VALUE, cachedDragY1 = Integer.MIN_VALUE;
    private int cachedDragX2 = Integer.MIN_VALUE, cachedDragY2 = Integer.MIN_VALUE;
    private @Nullable SchematicBreakdown cachedDragBreakdown = null;

    public TempInfoPanel(Host host){
        this.host = host;
        TileForensics.init();

        Events.on(WorldLoadEvent.class, e -> reset());
        Events.on(ResetEvent.class, e -> reset());
    }

    public void reset(){
        activeKind = ContextKind.none;
        lastSignature = "";
        clearDragCache();
        if(contentTable != null){
            contentTable.clearChildren();
        }
    }

    private void clearDragCache(){
        cachedDragKind = ContextKind.none;
        cachedDragX1 = cachedDragY1 = cachedDragX2 = cachedDragY2 = Integer.MIN_VALUE;
        cachedDragBreakdown = null;
    }

    private SchematicBreakdown getCachedRegionBreakdown(ContextKind kind, int x1, int y1, int x2, int y2, boolean ghostPlans){
        if(cachedDragKind == kind && cachedDragX1 == x1 && cachedDragY1 == y1 && cachedDragX2 == x2 && cachedDragY2 == y2 && cachedDragBreakdown != null){
            return cachedDragBreakdown;
        }
        SchematicBreakdown bd = ghostPlans
            ? buildGhostRebuildBreakdown(x1, y1, x2, y2)
            : SchematicBreakdown.fromRegion(x1, y1, x2, y2);
        cachedDragKind = kind;
        cachedDragX1 = x1;
        cachedDragY1 = y1;
        cachedDragX2 = x2;
        cachedDragY2 = y2;
        cachedDragBreakdown = bd;
        return bd;
    }

    public ContextKind activeKind(){
        return activeKind;
    }

    public boolean hasActiveContext(){
        return activeKind != ContextKind.none;
    }

    public String getHeaderTitle(){
        return switch(activeKind){
            case massBreak -> Core.bundle.get("sidebar.tempinfo.title.massbreak", "Deconstruct");
            case ghostRebuild -> Core.bundle.get("sidebar.tempinfo.title.rebuild", "Ghost Rebuild");
            case dragRegion -> Core.bundle.get("sidebar.tempinfo.title.region", "Selected Area");
            case holdSchematic -> Core.bundle.get("sidebar.tempinfo.title.schematic", "Schematic");
            case tileForensics -> Core.bundle.get("sidebar.tempinfo.title.forensics", "Forensics");
            default -> Core.bundle.get("sidebar.tools.tempinfo", "Info");
        };
    }

    public Table buildPage(){
        Table page = new Table();
        page.top().left();

        contentTable = new Table();
        contentTable.top().left().margin(SidebarTheme.HEADER_HEIGHT + 6f, 8f, 10f, 8f);

        scrollPane = new ScrollPane(contentTable, Styles.noBarPane);
        scrollPane.setScrollingDisabled(true, false);
        scrollPane.setFadeScrollBars(true);
        scrollPane.setFlickScroll(false);
        scrollPane.setCancelTouchFocus(false);
        host.guardScrollFocus(scrollPane);

        page.add(scrollPane).width(SidebarTheme.DRAWER_WIDTH).growY().top().left();
        return page;
    }

    /** Evaluates current live gameplay state and updates the temporary context + panel contents. */
    public void pollContext(boolean isHoldingExternalSticker){
        if(state == null || !state.isGame() || state.isEditor() || control == null || control.input == null || ui == null || !ui.hudfrag.shown()){
            setContextNone();
            return;
        }

        DesktopInput di = control.input instanceof DesktopInput d ? d : null;
        int curX = di != null ? World.toTile(Core.input.mouseWorldX()) : -1;
        int curY = di != null ? World.toTile(Core.input.mouseWorldY()) : -1;

        // 1. Mass Deconstruct drag box
        if(di != null && !Core.scene.hasKeyboard() && di.mode == PlaceMode.breaking && di.selectX != -1 && di.selectY != -1){
            int dx = Math.abs(curX - di.selectX) + 1;
            int dy = Math.abs(curY - di.selectY) + 1;
            if(dx * dy >= 2){
                SchematicBreakdown bd = getCachedRegionBreakdown(ContextKind.massBreak, di.selectX, di.selectY, curX, curY, false);
                if(!bd.isEmpty()){
                    String sig = "brk:" + di.selectX + "," + di.selectY + "," + curX + "," + curY + ":" + bd.totalBuildings;
                    applyContext(ContextKind.massBreak, sig, () -> rebuildMassBreak(bd));
                    return;
                }
            }
        }

        // 2. Ghost Rebuild selection box
        if(di != null && !Core.scene.hasKeyboard() && di.mode != PlaceMode.breaking
            && Core.input.keyDown(Binding.rebuildSelect) && di.schemX != -1 && di.schemY != -1){
            SchematicBreakdown bd = getCachedRegionBreakdown(ContextKind.ghostRebuild, di.schemX, di.schemY, curX, curY, true);
            if(!bd.isEmpty()){
                String sig = "reb:" + di.schemX + "," + di.schemY + "," + curX + "," + curY + ":" + bd.totalBuildings;
                applyContext(ContextKind.ghostRebuild, sig, () -> rebuildGhostRebuild(bd));
                return;
            }
        }

        // 3. Drag-select region (F + drag)
        if(di != null && !Core.scene.hasKeyboard() && di.mode != PlaceMode.breaking
            && Core.input.keyDown(Binding.schematicSelect) && di.schemX != -1 && di.schemY != -1){
            SchematicBreakdown bd = getCachedRegionBreakdown(ContextKind.dragRegion, di.schemX, di.schemY, curX, curY, false);
            if(!bd.isEmpty()){
                String sig = "reg:" + di.schemX + "," + di.schemY + "," + curX + "," + curY + ":" + bd.totalBuildings;
                applyContext(ContextKind.dragRegion, sig, () -> rebuildSchematicOrRegion(bd, null, di.schemX, di.schemY, curX, curY));
                return;
            }
        }

        clearDragCache();

        // 4. Holding a schematic to place
        if(di != null && di.lastSchematic != null && !di.selectPlans.isEmpty()){
            String sig = "sch:" + System.identityHashCode(di.lastSchematic) + ":" + di.selectPlans.size;
            applyContext(ContextKind.holdSchematic, sig, () -> {
                SchematicBreakdown bd = SchematicBreakdown.fromPlans(di.selectPlans);
                rebuildSchematicOrRegion(bd, di.lastSchematic, 0, 0, 0, 0);
            });
            return;
        }

        // 5. Alt-hover Tile Forensics (including recently broken empty tiles)
        if(!isHoldingExternalSticker && !Core.scene.hasKeyboard() && !Core.scene.hasMouse()
            && (Core.input.keyDown(KeyCode.altLeft) || Core.input.keyDown(KeyCode.altRight))
            && world != null && world.tiles != null){
            Tile hovered = world.tileWorld(Core.input.mouseWorldX(), Core.input.mouseWorldY());
            Seq<TileForensics.Record> hist = TileForensics.getHistoryForTile(hovered);
            if(hovered != null && hist != null && !hist.isEmpty()){
                long nowSec = Time.millis() / 1000L;
                int pos = hovered.build != null && hovered.build.tile != null ? hovered.build.tile.pos() : hovered.pos();
                String sig = "for:" + pos + ":" + TileForensics.version() + ":" + nowSec;
                applyContext(ContextKind.tileForensics, sig, () -> rebuildForensics(hovered, hist));
                return;
            }
        }

        setContextNone();
    }

    private void setContextNone(){
        if(activeKind != ContextKind.none){
            activeKind = ContextKind.none;
            lastSignature = "";
            if(contentTable != null) contentTable.clearChildren();
        }
    }

    private void applyContext(ContextKind kind, String sig, Runnable rebuilder){
        boolean kindChanged = activeKind != kind;
        activeKind = kind;
        if(kindChanged){
            host.onHeaderTitleChanged(getHeaderTitle());
        }
        if(!sig.equals(lastSignature)){
            lastSignature = sig;
            if(contentTable != null){
                contentTable.clearChildren();
                rebuilder.run();
            }
        }
    }

    private void rebuildSchematicOrRegion(SchematicBreakdown bd, @Nullable Schematic schem, int x1, int y1, int x2, int y2){
        if(contentTable == null) return;
        float maxW = SidebarTheme.DRAWER_WIDTH - 24f;
        if(schem != null){
            String name = schem.name() != null && !schem.name().isEmpty() ? schem.name() : Core.bundle.get("schematic", "Schematic");
            contentTable.add("[accent]" + name + "[] [lightgray](" + schem.width + "x" + schem.height + ")[]", Styles.outlineLabel)
                .wrap().width(maxW).left().fontScale(0.92f).padBottom(6f).row();
        }else{
            int w = Math.abs(x2 - x1) + 1;
            int h = Math.abs(y2 - y1) + 1;
            contentTable.add("[accent]" + w + "x" + h + "[] [lightgray]" + Core.bundle.format("schematic.breakdown.buildings", bd.totalBuildings) + "[]", Styles.outlineLabel)
                .left().fontScale(0.92f).padBottom(6f).row();
        }
        bd.buildInto(contentTable, false, true, 3);
    }

    private void rebuildMassBreak(SchematicBreakdown bd){
        if(contentTable == null) return;
        bd.buildInto(contentTable, false, true, 3);
    }

    private static SchematicBreakdown buildGhostRebuildBreakdown(int x1, int y1, int x2, int y2){
        if(player == null || player.team() == null) return new SchematicBreakdown();
        int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
        int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
        ObjectIntMap<Block> counts = new ObjectIntMap<>();
        Queue<BlockPlan> plans = player.team().data().plans;
        if(plans != null){
            for(int i = 0; i < plans.size; i++){
                BlockPlan p = plans.get(i);
                if(p != null && p.block != null && p.x >= minX && p.x <= maxX && p.y >= minY && p.y <= maxY){
                    counts.increment(p.block, 0, 1);
                }
            }
        }
        return SchematicBreakdown.buildFromCounts(counts);
    }

    private void rebuildGhostRebuild(SchematicBreakdown bd){
        if(contentTable == null) return;
        contentTable.add("[accent]" + Core.bundle.format("sidebar.tempinfo.rebuild.count", bd.totalBuildings) + "[]", Styles.outlineLabel)
            .left().fontScale(0.92f).padBottom(6f).row();
        bd.buildInto(contentTable, false, true, 3);
    }

    private void rebuildForensics(Tile tile, Seq<TileForensics.Record> hist){
        if(contentTable == null) return;
        float maxW = SidebarTheme.DRAWER_WIDTH - 24f;
        int tx = tile.build != null ? tile.build.tileX() : tile.x;
        int ty = tile.build != null ? tile.build.tileY() : tile.y;
        String current = tile.build != null && tile.build.block != null
            ? tile.build.block.localizedName
            : Core.bundle.get("sidebar.tempinfo.forensics.empty", "Empty Tile");

        contentTable.add("[accent]" + current + "[] [lightgray](" + tx + ", " + ty + ")[]", Styles.outlineLabel)
            .wrap().width(maxW).left().fontScale(0.94f).padBottom(6f).row();

        long now = Time.millis();
        for(int i = 0; i < hist.size; i++){
            TileForensics.Record r = hist.get(i);
            String actCol = switch(r.action){
                case built -> "[#7ee787]";
                case deconstructed, destroyed -> "[scarlet]";
                case configured -> "[accent]";
                case rotated -> "[sky]";
            };
            String actLabel = Core.bundle.get("forensics.action." + r.action.name(), r.action.name());
            String line1 = "[lightgray]" + TileForensics.formatAge(now, r.timestampMs) + "[]  [white]" + r.actor + "[]";
            String line2 = actCol + actLabel + "[] " + r.blockName + (r.detail != null ? " [lightgray](" + r.detail + ")[]" : "");
            contentTable.table(Styles.black5, row -> {
                row.left().margin(5f);
                row.add(line1, Styles.outlineLabel).wrap().width(maxW - 14f).left().fontScale(0.82f).row();
                row.add(line2, Styles.outlineLabel).wrap().width(maxW - 14f).left().fontScale(0.84f).row();
            }).width(maxW).left().padBottom(4f).row();
        }
    }
}
