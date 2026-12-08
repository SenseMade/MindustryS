package mindustry.world.modules;

import arc.math.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.type.*;

import java.util.*;

import static mindustry.Vars.*;

public class ItemModule extends BlockModule{
    public static final ItemModule empty = new ItemModule();

    /** Total number of samples of flow rate that are taken. */
    public static int flowWindowSize = 12;
    /** Interval between which samples are added to the window, in ticks. */
    public static float flowPollInterval = 10f;
    /** Visual refresh rate of the value, in ticks. Doesn't affect values, just reduces high-frequency flickering. */
    public static float flowVisualRefreshInterval = 15f;
    /** Minimum elapsed game ticks (0.5s) before displaying cumulative flux rates. */
    public static float flowWarmupTicks = 30f;

    private static float[] cacheTotals;
    private static float cacheTotalAll;
    private static float cacheElapsedTicks;
    private static float[] displayFlow;
    private static float displayTotalFlow = -1f;
    private static final Bits cacheBits = new Bits();
    private static final Seq<Item> cacheFlowOrder = new Seq<>(Item.class);
    private static final Seq<Item> emptyFlowOrder = new Seq<>(0);
    private static int cacheFlowOrderVersion = 0;
    private static int lastRefreshedOrderVersion = -1;
    private static final Interval flowTimer = new Interval(2);

    protected int[] items = new int[content.items().size];
    protected int total;
    protected int takeRotation;

    private boolean flowActive;

    public ItemModule copy(){
        ItemModule out = new ItemModule();
        out.set(this);
        return out;
    }

    public void set(ItemModule other){
        total = other.total;
        takeRotation = other.takeRotation;
        System.arraycopy(other.items, 0, items, 0, items.length);
    }

    public void updateFlow(){
        int len = content.items().size;
        if(items.length != len) items = Arrays.copyOf(items, len);

        if(!flowActive || cacheTotals == null || cacheTotals.length != len || displayFlow == null || displayFlow.length != len){
            if(cacheTotals == null || cacheTotals.length != len){
                cacheTotals = new float[len];
                displayFlow = new float[len];
            }else{
                Arrays.fill(cacheTotals, 0f);
            }
            Arrays.fill(displayFlow, -1f);
            cacheTotalAll = 0f;
            cacheElapsedTicks = 0f;
            displayTotalFlow = -1f;
            cacheBits.clear();
            cacheFlowOrder.clear();
            cacheFlowOrderVersion++;
            lastRefreshedOrderVersion = -1;
            flowTimer.clear();
            flowActive = true;
        }

        if(state == null || !state.isPaused()){
            cacheElapsedTicks += Time.delta;
        }

        if(cacheElapsedTicks >= flowWarmupTicks && (displayTotalFlow < 0f || cacheFlowOrderVersion != lastRefreshedOrderVersion || flowTimer.get(0, flowVisualRefreshInterval))){
            float invElapsed = 1f / cacheElapsedTicks;
            displayTotalFlow = cacheTotalAll * invElapsed;
            for(int i = 0; i < len; i++){
                displayFlow[i] = cacheTotals[i] * invElapsed;
            }
            lastRefreshedOrderVersion = cacheFlowOrderVersion;
        }
    }

    public void stopFlow(){
        flowActive = false;
    }

    public int length(){
        return items.length;
    }

    /** @return a specific item's cumulative flow rate in items/s; any value < 0 means not ready.*/
    public float getFlowRate(Item item){
        return (!flowActive || displayFlow == null || item.id >= displayFlow.length || displayFlow[item.id] < 0f) ? -1f : displayFlow[item.id] * 60f;
    }

    /** @return total cumulative flow rate across all items in items/s; any value < 0 means not ready.*/
    public float getTotalFlowRate(){
        return !flowActive || displayTotalFlow < 0f ? -1f : displayTotalFlow * 60f;
    }

    public Seq<Item> flowOrder(){
        return flowActive ? cacheFlowOrder : emptyFlowOrder;
    }

    public int flowOrderVersion(){
        return flowActive ? cacheFlowOrderVersion : -1;
    }

    public boolean hasFlowItem(Item item){
        return flowActive && cacheBits.get(item.id);
    }

    public void each(ItemConsumer cons){
        for(int i = 0; i < items.length; i++){
            if(items[i] != 0){
                cons.accept(content.item(i), items[i]);
            }
        }
    }

    public float sum(ItemCalculator calc){
        float sum = 0f;
        for(int i = 0; i < items.length; i++){
            if(items[i] > 0){
                sum += calc.get(content.item(i), items[i]);
            }
        }
        return sum;
    }

    public boolean has(int id){
        return items[id] > 0;
    }

    public boolean has(Item item){
        return get(item) > 0;
    }

    public boolean has(Item item, int amount){
        return get(item) >= amount;
    }

    public boolean has(ItemStack[] stacks){
        for(ItemStack stack : stacks){
            if(!has(stack.item, stack.amount)) return false;
        }
        return true;
    }

    public boolean has(ItemSeq items){
        for(Item item : content.items()){
            if(!has(item, items.get(item))){
                return false;
            }
        }
        return true;
    }

    public boolean has(Iterable<ItemStack> stacks){
        for(ItemStack stack : stacks){
            if(!has(stack.item, stack.amount)) return false;
        }
        return true;
    }

    public boolean has(ItemStack[] stacks, float multiplier){
        for(ItemStack stack : stacks){
            if(stack.item.id >= items.length || !has(stack.item, Math.round(stack.amount * multiplier))) return false;
        }
        return true;
    }

    /**
     * Returns true if this entity has at least one of each item in each stack.
     */
    public boolean hasOne(ItemStack[] stacks){
        for(ItemStack stack : stacks){
            if(!has(stack.item, 1)) return false;
        }
        return true;
    }

    public boolean empty(){
        return total == 0;
    }

    public int total(){
        return total;
    }

    public boolean any(){
        return total > 0;
    }

    public @Nullable Item first(){
        for(int i = 0; i < items.length; i++){
            if(items[i] > 0){
                return content.item(i);
            }
        }
        return null;
    }

    public @Nullable Item take(){
        for(int i = 0; i < items.length; i++){
            int index = (i + takeRotation);
            if(index >= items.length) index -= items.length;
            if(items[index] > 0){
                items[index] --;
                total --;
                takeRotation = index + 1;
                return content.item(index);
            }
        }
        return null;
    }

    public int get(int id){
        return items[id];
    }

    public int get(Item item){
        return items[item.id];
    }

    public void set(Item item, int amount){
        total += (amount - items[item.id]);
        items[item.id] = amount;
    }

    public void add(Iterable<ItemStack> stacks){
        for(ItemStack stack : stacks){
            add(stack.item, stack.amount);
        }
    }

    public void add(ItemSeq stacks){
        stacks.each(this::add);
    }

    public void add(ItemModule items){
        for(int i = 0; i < items.items.length; i++){
            add(i, items.items[i]);
        }
    }

    public void add(Item item, int amount){
        add(item.id, amount);
    }

    private void recordFlow(int itemId, int amount){
        if(flowActive && cacheTotals != null && itemId >= 0 && itemId < cacheTotals.length){
            cacheTotals[itemId] += amount;
            cacheTotalAll += amount;
            if(amount > 0 && !cacheBits.get(itemId)){
                cacheBits.set(itemId);
                Item item = content.item(itemId);
                if(item != null){
                    cacheFlowOrder.add(item);
                    cacheFlowOrderVersion++;
                }
            }
        }
    }

    private void add(int item, int amount){
        items[item] += amount;
        total += amount;
        recordFlow(item, amount);
    }

    public void handleFlow(Item item, int amount){
        recordFlow(item.id, amount);
    }

    public void undoFlow(Item item){
        if(flowActive && cacheTotals != null && item != null && item.id >= 0 && item.id < cacheTotals.length){
            float sub = Math.min(1f, cacheTotals[item.id]);
            if(sub > 0f){
                cacheTotals[item.id] -= sub;
                cacheTotalAll = Math.max(0f, cacheTotalAll - sub);
            }
        }
    }

    public void remove(Item item, int amount){
        amount = Math.min(amount, items[item.id]);

        items[item.id] -= amount;
        total -= amount;
    }

    public void remove(ItemStack[] stacks){
        for(ItemStack stack : stacks) remove(stack.item, stack.amount);
    }

    public void remove(ItemSeq stacks){
        stacks.each(this::remove);
    }

    public void remove(Iterable<ItemStack> stacks){
        for(ItemStack stack : stacks) remove(stack.item, stack.amount);
    }

    public void remove(ItemStack stack){
        remove(stack.item, stack.amount);
    }

    public void clear(){
        Arrays.fill(items, 0);
        total = 0;
    }

    public void checkArrayCapacity(int size){
        if(items.length != size) items = Arrays.copyOf(items, size);
        cacheTotals = null;
        displayFlow = null;
        displayTotalFlow = -1f;
        cacheTotalAll = 0f;
        cacheElapsedTicks = 0f;
        cacheBits.clear();
        cacheFlowOrder.clear();
        cacheFlowOrderVersion++;
        lastRefreshedOrderVersion = -1;
        flowActive = false;
    }

    @Override
    public void write(Writes write){
        int amount = 0;
        for(int item : items){
            if(item > 0) amount++;
        }

        write.s(amount);

        for(int i = 0; i < items.length; i++){
            if(items[i] > 0){
                write.s(i); //item ID
                write.i(items[i]); //item amount
            }
        }
    }

    @Override
    public void read(Reads read, boolean legacy){
        //just in case, reset items
        Arrays.fill(items, 0);
        int count = legacy ? read.ub() : read.s();
        total = 0;

        for(int j = 0; j < count; j++){
            int itemid = legacy ? read.ub() : read.s();
            int itemamount = read.i();
            Item item = content.item(itemid);
            if(item != null){
                items[item.id] = itemamount;
                total += itemamount;
            }
        }
    }

    public interface ItemConsumer{
        void accept(Item item, int amount);
    }

    public interface ItemCalculator{
        float get(Item item, int amount);
    }

    @Override
    public String toString(){
        var res = new StringBuilder();
        res.append("ItemModule{");
        boolean any = false;
        for(int i = 0; i < items.length; i++){
            if(items[i] != 0){
                res.append(content.items().get(i).name).append(":").append(items[i]).append(",");
                any = true;
            }
        }
        if(any){
            res.setLength(res.length() - 1);
        }
        res.append("}");
        return res.toString();
    }
}
