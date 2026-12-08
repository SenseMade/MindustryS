package mindustry.world.blocks.defense.turrets;

import arc.audio.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.annotations.Annotations.*;
import mindustry.async.*;
import mindustry.content.*;
import mindustry.entities.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.world.meta.*;

import static mindustry.Vars.*;

public class PointDefenseTurret extends ReloadTurret{
    public final int timerTarget = timers++;
    public float retargetTime = 5f;

    public @Load(value = "@-base", fallback = "block-@size") TextureRegion baseRegion;

    public Color color = Color.white;
    public Effect beamEffect = Fx.pointBeam;
    public Effect hitEffect = Fx.pointHit;
    public Effect shootEffect = Fx.sparkShoot;

    public Sound shootSound = Sounds.shootSegment;

    public float shootCone = 5f;
    public float bulletDamage = 10f;
    public float shootLength = 3f;

    public PointDefenseTurret(String name){
        super(name);

        rotateSpeed = 20f;
        reload = 30f;

        coolantMultiplier = 2f;
        drawCached = true;
    }

    @Override
    public TextureRegion[] icons(){
        return new TextureRegion[]{baseRegion, region};
    }

    @Override
    public void setStats(){
        super.setStats();

        stats.add(Stat.reload, 60f / reload, StatUnit.perSecond);
        stats.add(Stat.damage, bulletDamage, StatUnit.none);
    }

    public class PointDefenseBuild extends ReloadTurretBuild{
        public @Nullable Bullet target;
        private transient @Nullable Bullet bestTarget;
        private transient float bestDst2;

        @Override
        public void updateTile(){

            //retarget
            if(timer(timerTarget, retargetTime)){
                bestTarget = null;
                bestDst2 = Float.MAX_VALUE;
                Groups.bullet.intersect(x - range, y - range, range * 2f, range * 2f, b -> {
                    if(b.team != team && b.type != null && b.type.hittable){
                        float d2 = b.dst2(this);
                        if(d2 < bestDst2){
                            bestDst2 = d2;
                            bestTarget = b;
                        }
                    }
                });
                target = bestTarget;
                bestTarget = null;
            }

            //pooled bullets
            if(target != null && !target.isAdded()){
                target = null;
            }

            if(coolant != null && reloadCounter < reload){
                updateCooling();
            }

            //look at target
            if(target != null && target.within(this, range) && target.team != team && target.type() != null && target.type().hittable){
                float dest = angleTo(target);
                rotation = Angles.moveToward(rotation, dest, rotateSpeed * edelta());
                reloadCounter += edelta();

                //shoot when possible
                if(Angles.within(rotation, dest, shootCone) && reloadCounter >= reload){
                    if(ParallelContext.isInParallelPass()){
                        ParallelContext.defer(this::fireAtTarget);
                    }else{
                        fireAtTarget();
                    }
                }
            }
        }

        void fireAtTarget(){
            if(!isValid() || target == null || !target.isAdded() || !target.within(this, range) || target.team == team || target.type() == null || !target.type().hittable){
                if(target != null && !target.isAdded()){
                    target = null;
                }
                return;
            }

            float realDamage = bulletDamage * state.rules.blockDamage(team);
            if(target.damage() > realDamage){
                target.damage(target.damage() - realDamage);
            }else{
                target.remove();
            }

            float mx = x + Angles.trnsx(rotation, shootLength);
            float my = y + Angles.trnsy(rotation, shootLength);

            beamEffect.at(mx, my, rotation, color, new Vec2().set(target));
            shootEffect.at(mx, my, rotation, color);
            hitEffect.at(target.x, target.y, color);
            shootSound.at(mx, my, Mathf.random(0.9f, 1.1f));
            reloadCounter = 0;
        }

        @Override
        public boolean shouldConsume(){
            return super.shouldConsume() && target != null;
        }

        @Override
        public void drawCached(){
            Draw.rect(baseRegion, x, y);
        }

        @Override
        public void draw(){
            float rot = rotation - 90;
            boolean instanced = renderer != null && renderer.instanced.isActive() && Math.abs(Draw.z() - Layer.block) < 0.001f;
            if(!instanced || !renderer.instanced.addTurretShadow(region, x - (size / 2f), y - (size / 2f), rot, Pal.shadow)){
                Drawf.shadow(region, x - (size / 2f), y - (size / 2f), rot);
            }
            if(!instanced || !renderer.instanced.addTurretBody(region, x, y, rot)){
                Draw.rect(region, x, y, rot);
            }
        }

        @Override
        public void write(Writes write){
            super.write(write);

            write.f(rotation);
        }

        @Override
        public void read(Reads read, byte revision){
            super.read(read, revision);

            rotation = read.f();
        }
    }
}
