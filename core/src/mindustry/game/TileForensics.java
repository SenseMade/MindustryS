package mindustry.game;

import arc.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.ctype.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.world.*;

/**
 * Lightweight rolling per-tile action history (built, deconstructed, configured, rotated, destroyed)
 * captured directly from engine events in both Singleplayer and Multiplayer with no server plugin needed.
 */
public final class TileForensics{
    public static final int MAX_EVENTS_PER_TILE = 8;
    public static final int MAX_TRACKED_TILES = 8192;

    public enum Action{
        built, deconstructed, configured, rotated, destroyed
    }

    public static final class Record{
        public final long timestampMs;
        public final String actor;
        public final Action action;
        public final String blockName;
        public final @Nullable String detail;

        public Record(long timestampMs, String actor, Action action, String blockName, @Nullable String detail){
            this.timestampMs = timestampMs;
            this.actor = actor;
            this.action = action;
            this.blockName = blockName;
            this.detail = detail;
        }
    }

    private static final IntMap<Seq<Record>> historyByPos = new IntMap<>(512);
    private static final IntSeq insertionOrder = new IntSeq(512);
    private static final IntMap<String> lastKnownBlock = new IntMap<>(512);
    private static final IntMap<Block> lastKnownBlockType = new IntMap<>(512);
    private static final Seq<Tile> tmpFootprint = new Seq<>(16);
    private static boolean initialized = false;
    private static int version = 0;

    private TileForensics(){}

    public static void init(){
        if(initialized) return;
        initialized = true;

        Events.on(WorldLoadEvent.class, e -> clear());
        Events.on(ResetEvent.class, e -> clear());

        // Capture pre-existing block name + footprint BEFORE deconstruction turns it into ConstructBlock / Air
        Events.on(BlockBuildBeginEvent.class, e -> {
            if(e.tile == null) return;
            Block prev = null;
            if(e.tile.build instanceof mindustry.world.blocks.ConstructBlock.ConstructBuild cb){
                prev = cb.previous != null ? cb.previous : cb.current;
            }else if(e.tile.block() != null && !e.tile.block().isAir()){
                prev = e.tile.block();
            }
            if(prev != null && !prev.isAir()){
                rememberBlock(e.tile, prev);
            }
        });

        Events.on(BlockBuildEndEvent.class, e -> {
            if(e.tile == null) return;
            int pos = e.tile.pos();
            String actor = resolveUnitActor(e.unit);
            if(e.breaking){
                Block knownBlock = lastKnownBlockType.get(pos);
                String blockName = lastKnownBlock.get(pos,
                    knownBlock != null ? knownBlock.localizedName
                        : (e.tile.block() != null && !e.tile.block().isAir() ? e.tile.block().localizedName : "Block"));
                recordFootprint(e.tile, knownBlock, actor, Action.deconstructed, blockName, null);
            }else{
                Block built = e.tile.block();
                String blockName = built != null && !built.isAir() ? built.localizedName : "Block";
                if(built != null && !built.isAir()) rememberBlock(e.tile, built);
                record(pos, actor, Action.built, blockName, formatConfigDetail(e.config));
            }
        });

        Events.on(ConfigEvent.class, e -> {
            if(e.tile == null || e.tile.tile == null) return;
            int pos = e.tile.tile.pos();
            String actor = e.player != null ? e.player.plainName() : Core.bundle.get("forensics.actor.system", "System");
            Block blk = e.tile.block;
            String blockName = blk != null ? blk.localizedName : "Block";
            if(blk != null && !blk.isAir()) rememberBlock(e.tile.tile, blk);
            record(pos, actor, Action.configured, blockName, formatConfigDetail(e.value));
        });

        Events.on(BuildRotateEvent.class, e -> {
            if(e.build == null || e.build.tile == null) return;
            int pos = e.build.tile.pos();
            String actor = resolveUnitActor(e.unit);
            Block blk = e.build.block;
            String blockName = blk != null ? blk.localizedName : "Block";
            if(blk != null && !blk.isAir()) rememberBlock(e.build.tile, blk);
            record(pos, actor, Action.rotated, blockName, e.previous + " -> " + e.build.rotation);
        });

        Events.on(BlockDestroyEvent.class, e -> {
            if(e.tile == null) return;
            int pos = e.tile.pos();
            Block destroyed = (e.tile.block() != null && !e.tile.block().isAir())
                ? e.tile.block()
                : lastKnownBlockType.get(pos);
            String blockName = destroyed != null && !destroyed.isAir()
                ? destroyed.localizedName
                : lastKnownBlock.get(pos, "Block");
            recordFootprint(e.tile, destroyed, Core.bundle.get("forensics.actor.combat", "Combat"), Action.destroyed, blockName, null);
        });
    }

    private static void rememberBlock(Tile center, Block block){
        int pos = center.pos();
        lastKnownBlock.put(pos, block.localizedName);
        lastKnownBlockType.put(pos, block);
    }

    private static void recordFootprint(Tile center, @Nullable Block block, String actor, Action action, String blockName, @Nullable String detail){
        if(block != null && block.size > 1){
            tmpFootprint.clear();
            center.getLinkedTilesAs(block, tmpFootprint);
            if(tmpFootprint.size > 0){
                for(int i = 0; i < tmpFootprint.size; i++){
                    Tile t = tmpFootprint.get(i);
                    if(t != null) record(t.pos(), actor, action, blockName, detail);
                }
                return;
            }
        }
        record(center.pos(), actor, action, blockName, detail);
    }

    public static void clear(){
        historyByPos.clear();
        insertionOrder.clear();
        lastKnownBlock.clear();
        lastKnownBlockType.clear();
        version++;
    }

    public static int version(){
        return version;
    }

    public static void record(int tilePos, String actor, Action action, String blockName, @Nullable String detail){
        Seq<Record> list = historyByPos.get(tilePos);
        if(list == null){
            if(historyByPos.size >= MAX_TRACKED_TILES && insertionOrder.size > 0){
                int evict = insertionOrder.removeIndex(0);
                historyByPos.remove(evict);
                lastKnownBlock.remove(evict);
                lastKnownBlockType.remove(evict);
            }
            list = new Seq<>(false, 4);
            historyByPos.put(tilePos, list);
            insertionOrder.add(tilePos);
        }
        list.insert(0, new Record(Time.millis(), actor != null && !actor.isEmpty() ? actor : "Unknown", action, blockName != null ? blockName : "Block", detail));
        if(list.size > MAX_EVENTS_PER_TILE){
            list.truncate(MAX_EVENTS_PER_TILE);
        }
        version++;
    }

    /** Returns recorded history for the given tile position (newest first), or null if none. */
    public static @Nullable Seq<Record> getHistory(int tilePos){
        Seq<Record> list = historyByPos.get(tilePos);
        return (list == null || list.isEmpty()) ? null : list;
    }

    /** Resolves history for a tile, checking its multi-tile building center position when present. */
    public static @Nullable Seq<Record> getHistoryForTile(@Nullable Tile tile){
        if(tile == null) return null;
        if(tile.build != null && tile.build.tile != null){
            Seq<Record> buildHist = getHistory(tile.build.tile.pos());
            if(buildHist != null) return buildHist;
        }
        return getHistory(tile.pos());
    }

    private static String resolveUnitActor(@Nullable Unit u){
        if(u == null) return Core.bundle.get("forensics.actor.system", "System");
        if(u.isPlayer() && u.getPlayer() != null){
            String p = u.getPlayer().plainName();
            if(p != null && !p.isEmpty()) return p;
        }
        return u.type != null ? u.type.localizedName : "Unit";
    }

    private static @Nullable String formatConfigDetail(@Nullable Object val){
        if(val == null) return null;
        if(val instanceof UnlockableContent uc) return uc.localizedName;
        if(val instanceof Boolean b) return b ? "ON" : "OFF";
        if(val instanceof Integer i) return Integer.toString(i);
        if(val instanceof Point2 p) return "(" + p.x + ", " + p.y + ")";
        if(val instanceof String s){
            String trimmed = s.trim();
            if(trimmed.isEmpty()) return null;
            return trimmed.length() > 28 ? trimmed.substring(0, 28) + "..." : trimmed;
        }
        return null;
    }

    public static String formatAge(long nowMs, long timestampMs){
        long sec = Math.max(0L, (nowMs - timestampMs) / 1000L);
        if(sec < 60L) return sec + "s";
        long min = sec / 60L;
        if(min < 60L) return min + "m " + (sec % 60L) + "s";
        return (min / 60L) + "h " + (min % 60L) + "m";
    }
}
