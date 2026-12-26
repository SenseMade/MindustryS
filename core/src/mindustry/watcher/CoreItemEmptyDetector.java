package mindustry.watcher;

import arc.struct.*;
import arc.util.*;
import mindustry.type.*;
import mindustry.world.modules.*;

import static mindustry.Vars.*;

/**
 * Hysteresis edge detector for Core Item Empty notifications.
 *
 * State machine per item:
 * <ul>
 *   <li><b>Unseen:</b> never had stock &gt; 0 yet (never fires).</li>
 *   <li><b>Armed:</b> eligible to fire once on hitting 0; moves to Cooling after firing.</li>
 *   <li><b>Cooling:</b> ignores {@code 0 -> 1 -> 0} trickle oscillation and only re-arms when
 *       stock recovers to {@code >= max(25, 2% of core capacity)} OR stays {@code > 0}
 *       continuously for {@code 15s} of unpaused simulation time.</li>
 * </ul>
 */
public final class CoreItemEmptyDetector{
    public static final int REARM_MIN_STOCK = 25;
    public static final float REARM_CAP_FRACTION = 0.02f;
    public static final long REARM_HOLD_MS = 15_000L;

    private final ObjectSet<Item> armedItems = new ObjectSet<>();
    private final ObjectSet<Item> coolingItems = new ObjectSet<>();
    private final ObjectMap<Item, Long> positiveSinceMs = new ObjectMap<>();

    public static int rearmStockThreshold(int coreCapacity){
        return Math.max(REARM_MIN_STOCK, Math.round(Math.max(0, coreCapacity) * REARM_CAP_FRACTION));
    }

    public void pollEmptied(@Nullable ItemModule items, int coreCapacity, long simNowMs, Seq<Item> outEmptied){
        outEmptied.clear();
        if(items == null || content == null) return;
        pollEmptied(items, content.items(), coreCapacity, simNowMs, outEmptied);
    }

    public void pollEmptied(@Nullable ItemModule items, @Nullable Seq<Item> catalog, int coreCapacity, long simNowMs, Seq<Item> outEmptied){
        outEmptied.clear();
        if(items == null || catalog == null) return;
        int stockThreshold = rearmStockThreshold(coreCapacity);

        for(int i = 0; i < catalog.size; i++){
            Item item = catalog.get(i);
            if(item == null) continue;
            int amount = items.get(item);

            if(armedItems.contains(item)){
                if(amount <= 0){
                    armedItems.remove(item);
                    coolingItems.add(item);
                    positiveSinceMs.remove(item);
                    outEmptied.add(item);
                }
            }else if(coolingItems.contains(item)){
                if(amount <= 0){
                    positiveSinceMs.remove(item);
                }else if(amount >= stockThreshold){
                    coolingItems.remove(item);
                    positiveSinceMs.remove(item);
                    armedItems.add(item);
                }else{
                    Long since = positiveSinceMs.get(item);
                    if(since == null){
                        positiveSinceMs.put(item, simNowMs);
                    }else if(simNowMs - since >= REARM_HOLD_MS){
                        coolingItems.remove(item);
                        positiveSinceMs.remove(item);
                        armedItems.add(item);
                    }
                }
            }else if(amount > 0){
                armedItems.add(item);
            }
        }
    }

    public boolean isArmed(@Nullable Item item){
        return item != null && armedItems.contains(item);
    }

    public boolean isCooling(@Nullable Item item){
        return item != null && coolingItems.contains(item);
    }

    public void reset(){
        armedItems.clear();
        coolingItems.clear();
        positiveSinceMs.clear();
    }
}
