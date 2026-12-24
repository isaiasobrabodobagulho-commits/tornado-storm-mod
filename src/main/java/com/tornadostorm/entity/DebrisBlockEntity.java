package com.tornadostorm.entity;

import com.tornadostorm.registry.ModEntities;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.NetworkHooks;

/**
 * Lightweight swirling block debris entity optimized for mobile GPUs/CPUs (Helio G99).
 * Orbits tightly around its parent TornadoEntity in an ascending spiral with smooth client lerpTo.
 */
public class DebrisBlockEntity extends Entity {

    private static final EntityDataAccessor<BlockState> BLOCK_STATE =
            SynchedEntityData.defineId(DebrisBlockEntity.class, EntityDataSerializers.BLOCK_STATE);

    private int parentTornadoId = -1;
    private float orbitAngle;
    private float orbitRadius;
    private float orbitHeight;
    private float angularSpeed;
    private float riseSpeed;
    private int maxLife = 85;
    private boolean released = false;

    public float spinX;
    public float spinY;
    public float spinZ;
    public float prevSpinX;
    public float prevSpinY;
    public float prevSpinZ;
    private float spinRateX;
    private float spinRateY;
    private float spinRateZ;

    // Smooth client position interpolation (eliminates 10Hz teleport stutter)
    private int lerpSteps = 0;
    private double lerpX, lerpY, lerpZ;

    public DebrisBlockEntity(EntityType<? extends DebrisBlockEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.blocksBuilding = false;
        this.spinRateX = 5.0F + this.random.nextFloat() * 10.0F;
        this.spinRateY = 6.0F + this.random.nextFloat() * 12.0F;
        this.spinRateZ = 4.0F + this.random.nextFloat() * 9.0F;
    }

    public static DebrisBlockEntity create(Level level, TornadoEntity tornado, BlockState state,
                                           double x, double y, double z, float startRadius) {
        DebrisBlockEntity debris = new DebrisBlockEntity(ModEntities.DEBRIS_BLOCK.get(), level);
        debris.setPos(x, y, z);
        debris.setBlockState(state);
        debris.parentTornadoId = tornado.getId();
        debris.orbitAngle = (float) Math.atan2(z - tornado.getZ(), x - tornado.getX());
        debris.orbitRadius = Math.max(1.2F, startRadius);
        debris.orbitHeight = (float) Math.max(0.5, y - tornado.getY());
        float scaleFactor = 1.0F + tornado.getScale().level * 0.22F;
        debris.angularSpeed = (0.20F + level.random.nextFloat() * 0.14F) * scaleFactor;
        debris.riseSpeed = (0.14F + level.random.nextFloat() * 0.16F) * scaleFactor;
        debris.maxLife = 65 + level.random.nextInt(55);
        return debris;
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(BLOCK_STATE, Blocks.DIRT.defaultBlockState());
    }

    public BlockState getBlockState() {
        return this.entityData.get(BLOCK_STATE);
    }

    public void setBlockState(BlockState state) {
        this.entityData.set(BLOCK_STATE, state == null ? Blocks.DIRT.defaultBlockState() : state);
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps, boolean teleport) {
        this.lerpX = x;
        this.lerpY = y;
        this.lerpZ = z;
        this.lerpSteps = Math.max(2, steps);
    }

    @Override
    public void tick() {
        super.tick();

        this.prevSpinX = this.spinX;
        this.prevSpinY = this.spinY;
        this.prevSpinZ = this.spinZ;
        this.spinX += this.spinRateX;
        this.spinY += this.spinRateY;
        this.spinZ += this.spinRateZ;

        if (this.level().isClientSide) {
            if (this.lerpSteps > 0) {
                double nx = this.getX() + (this.lerpX - this.getX()) / this.lerpSteps;
                double ny = this.getY() + (this.lerpY - this.getY()) / this.lerpSteps;
                double nz = this.getZ() + (this.lerpZ - this.getZ()) / this.lerpSteps;
                this.lerpSteps--;
                this.setPos(nx, ny, nz);
            }
            return;
        }

        if (this.tickCount > this.maxLife + 45) {
            this.discard();
            return;
        }

        if (!this.released) {
            Entity parent = this.parentTornadoId >= 0 ? this.level().getEntity(this.parentTornadoId) : null;
            if (parent instanceof TornadoEntity tornado && tornado.isAlive() && !tornado.isDissipating() && this.tickCount < this.maxLife) {
                float progress = Math.min(1.0F, this.orbitHeight / Math.max(10.0F, tornado.getScale().height * 0.72F));
                this.orbitAngle += this.angularSpeed;
                this.orbitHeight += this.riseSpeed;

                float targetRadius = tornado.getFunnelRadiusAt(progress) * (0.92F + 0.28F * (float) Math.sin(this.tickCount * 0.15F));
                this.orbitRadius += (targetRadius - this.orbitRadius) * 0.14F;

                double targetX = tornado.getX() + Math.cos(this.orbitAngle) * this.orbitRadius;
                double targetY = tornado.getY() + this.orbitHeight;
                double targetZ = tornado.getZ() + Math.sin(this.orbitAngle) * this.orbitRadius;

                Vec3 velocity = new Vec3(targetX - this.getX(), targetY - this.getY(), targetZ - this.getZ());
                this.setDeltaMovement(velocity);
                this.setPos(targetX, targetY, targetZ);

                if (progress >= 0.85F) {
                    releaseOutward();
                }
            } else {
                releaseOutward();
            }
        } else {
            this.noPhysics = false;
            Vec3 vel = this.getDeltaMovement().add(0.0, -0.055, 0.0).scale(0.98);
            this.setDeltaMovement(vel);
            this.move(MoverType.SELF, vel);
            if (this.onGround() || this.horizontalCollision || this.verticalCollision) {
                spawnBreakBurst();
                this.discard();
            }
        }
    }

    private void releaseOutward() {
        this.released = true;
        this.noPhysics = false;
        double flingSpeed = 0.48 + this.random.nextDouble() * 0.36;
        double vx = -Math.sin(this.orbitAngle) * flingSpeed + Math.cos(this.orbitAngle) * 0.30;
        double vz = Math.cos(this.orbitAngle) * flingSpeed + Math.sin(this.orbitAngle) * 0.30;
        this.setDeltaMovement(vx, 0.12 + this.random.nextDouble() * 0.20, vz);
    }

    private void spawnBreakBurst() {
        if (!this.level().isClientSide && this.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            BlockState state = getBlockState();
            serverLevel.sendParticles(
                    new BlockParticleOption(ParticleTypes.BLOCK, state),
                    this.getX(), this.getY() + 0.2, this.getZ(),
                    5, 0.25, 0.25, 0.25, 0.08
            );
        }
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains("BlockState", 10)) {
            this.setBlockState(NbtUtils.readBlockState(this.level().holderLookup(Registries.BLOCK), tag.getCompound("BlockState")));
        }
        this.released = tag.getBoolean("Released");
        this.maxLife = tag.contains("MaxLife") ? tag.getInt("MaxLife") : 80;
        this.orbitAngle = tag.getFloat("OrbitAngle");
        this.orbitRadius = tag.contains("OrbitRadius") ? tag.getFloat("OrbitRadius") : 2.0F;
        this.orbitHeight = tag.getFloat("OrbitHeight");
        this.angularSpeed = tag.contains("AngularSpeed") ? tag.getFloat("AngularSpeed") : 0.25F;
        this.riseSpeed = tag.contains("RiseSpeed") ? tag.getFloat("RiseSpeed") : 0.18F;
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put("BlockState", NbtUtils.writeBlockState(this.getBlockState()));
        tag.putBoolean("Released", this.released);
        tag.putInt("MaxLife", this.maxLife);
        tag.putFloat("OrbitAngle", this.orbitAngle);
        tag.putFloat("OrbitRadius", this.orbitRadius);
        tag.putFloat("OrbitHeight", this.orbitHeight);
        tag.putFloat("AngularSpeed", this.angularSpeed);
        tag.putFloat("RiseSpeed", this.riseSpeed);
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        return NetworkHooks.getEntitySpawningPacket(this);
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < 160.0 * 160.0;
    }
}
