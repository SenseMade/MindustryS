package mindustry.world.consumers;

import arc.math.*;
import arc.scene.ui.*;
import arc.util.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.meta.*;

/** Consumer class for blocks which consume power while being connected to a power graph. */
public class ConsumePower extends Consume{
    /** The maximum amount of power which can be processed per tick. This might influence efficiency or load a buffer. */
    public float usage;
    /** The maximum power capacity in power units. */
    public float capacity;
    /** True if the module can store power. */
    public boolean buffered;

    public ConsumePower(float usage, float capacity, boolean buffered){
        this.usage = usage;
        this.capacity = capacity;
        this.buffered = buffered;
    }

    protected ConsumePower(){
        this(0f, 0f, false);
    }

    @Override
    public void apply(Block block){
        block.hasPower = true;
        block.consPower = this;
    }

    @Override
    public boolean ignore(){
        return buffered;
    }

    /** Builds the compact lightning power status icon for the building info header. */
    public ReqImage buildIcon(Building build){
        Image img = new Image(Icon.power);
        img.setScaling(Scaling.fit);
        img.update(() -> {
            float status = build.power == null ? 0f : build.power.status;
            boolean idlePowered = build.power != null && Mathf.zero(requestedPower(build)) &&
                build.power.graph.getPowerProduced() + build.power.graph.getBatteryStored() > 0f;
            if(idlePowered || status >= 0.999f){
                img.setColor(Pal.powerLight);
            }else if(status > 0.001f){
                img.setColor(Pal.powerBar);
            }else{
                img.setColor(Pal.lightishGray);
            }
        });
        return new ReqImage(img, () ->
            build.power != null && (
                (Mathf.zero(requestedPower(build)) && build.power.graph.getPowerProduced() + build.power.graph.getBatteryStored() > 0f) ||
                build.power.status > 0.001f
            )
        );
    }

    @Override
    public float efficiency(Building build){
        return build.power.status;
    }

    @Override
    public void display(Stats stats){
        if(buffered){
            stats.add(Stat.powerCapacity, capacity, StatUnit.none);
        }else if(usage > 0f){
            stats.add(Stat.powerUse, usage * 60f, StatUnit.powerSecond);
        }
    }

    /**
     * Retrieves the amount of power which is requested for the given block and entity.
     * @param entity The entity which contains the power module.
     * @return The amount of power which is requested per tick.
     */
    public float requestedPower(Building entity){
        return buffered ?
            (1f - entity.power.status) * capacity :
            usage * (entity.shouldConsume() ? 1f : 0f);
    }


}
