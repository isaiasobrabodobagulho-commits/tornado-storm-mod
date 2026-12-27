package com.tornadostorm.storm;

import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.network.StormSyncPacket;
import com.tornadostorm.tornado.TornadoScale;
import com.tornadostorm.tornado.TornadoType;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * Represents a single atmospheric convective cell evolving across a 20-minute (24,000 tick) lifecycle:
 * Cumulus (0..25%) -> Cumulonimbus (25..55%) -> Supercell (55..90%) -> Dissipating (90..100%).
 *
 * Supercells develop strong rotating mesocyclones and can naturally drop descending tornadoes.
 */
public class StormCell {

    public static final int DEFAULT_LIFECYCLE_TICKS = 24000; // 20 real-time minutes at 20 TPS
    private static final int MISSING_TORNADO_GRACE_TICKS = 40;

    private final int id;
    private double x;
    private double y;
    private double z;

    private float radius;
    private float topHeight;
    private StormStage stage;
    private float stageProgress;
    private float lifecycleProgress;
    private float intensity;
    private float mesocycloneStrength;
    private float rainIntensity;

    private boolean hasTornado;
    private int tornadoScaleLevel;
    private float moveDirX;
    private float moveDirZ;
    private float rotationAngle;

    // Simulation state
    private float ageTicks;
    private int maxLifecycleTicks;
    private float moveSpeed;
    private int maxStageId; // Allows ambient fair-weather cumulus / cumulonimbus as well as full supercells
    private float sizeScale;
    private float peakMesoFactor;
    private int potentialTornadoScale;
    private boolean commandLocked;
    private boolean alreadySpawnedTornado;
    private int tornadoSpawnCooldown;
    private int missingTornadoTicks;
    private UUID linkedTornadoUuid;

    public StormCell(
            int id,
            double x,
            double y,
            double z,
            StormStage initialStage,
            int maxStageId,
            float moveDirX,
            float moveDirZ,
            float moveSpeed,
            float sizeScale,
            float peakMesoFactor,
            int potentialTornadoScale
    ) {
        this.id = id;
        this.x = x;
        this.y = y;
        this.z = z;
        this.maxLifecycleTicks = DEFAULT_LIFECYCLE_TICKS;
        this.maxStageId = Mth.clamp(maxStageId, StormStage.CUMULUS.id, StormStage.SUPERCELL.id);
        this.sizeScale = Mth.clamp(sizeScale, 0.70F, 1.55F);
        this.peakMesoFactor = Mth.clamp(peakMesoFactor, 0.55F, 1.0F);
        this.potentialTornadoScale = Mth.clamp(potentialTornadoScale, 0, 5);
        this.tornadoScaleLevel = -1;

        float len = (float) Math.hypot(moveDirX, moveDirZ);
        if (len < 0.001F) {
            this.moveDirX = 1.0F;
            this.moveDirZ = 0.0F;
        } else {
            this.moveDirX = moveDirX / len;
            this.moveDirZ = moveDirZ / len;
        }
        this.moveSpeed = Mth.clamp(moveSpeed, 0.02F, 0.22F);
        this.rotationAngle = (id * 1.37F) % Mth.TWO_PI;

        float initFrac = switch (initialStage) {
            case CUMULUS -> 0.04F;
            case CUMULONIMBUS -> 0.30F;
            case SUPERCELL -> 0.62F;
            case DISSIPATING -> 0.91F;
        };
        this.ageTicks = initFrac * this.maxLifecycleTicks;
        recomputeMetrics();
    }

    /**
     * Creates a Supercell paired directly above a spawned TornadoEntity so that
     * /tornado commands seamlessly appear on the Doppler radar (Hook Echo) and unified sky renderer.
     */
    public static StormCell createForTornado(int id, TornadoEntity tornado, RandomSource rand) {
        TornadoScale scale = tornado.getScale();
        float angle = tornado.getMoveAngle();
        float dirX = Mth.cos(angle);
        float dirZ = Mth.sin(angle);
        double cloudY = tornado.getY() + scale.height;

        float sizeScale = 0.85F + scale.level * 0.14F;
        StormCell cell = new StormCell(
                id,
                tornado.getX(),
                cloudY,
                tornado.getZ(),
                StormStage.SUPERCELL,
                StormStage.SUPERCELL.id,
                dirX,
                dirZ,
                tornado.isStationary() ? 0.0F : scale.moveSpeed,
                sizeScale,
                Mth.clamp(0.74F + scale.level * 0.052F, 0.72F, 1.0F),
                scale.level
        );
        cell.commandLocked = true;
        cell.alreadySpawnedTornado = true;
        cell.linkedTornadoUuid = tornado.getUUID();
        cell.hasTornado = true;
        cell.tornadoScaleLevel = scale.level;
        cell.ageTicks = 0.68F * cell.maxLifecycleTicks;
        cell.recomputeMetrics();
        // Ensure paired tornado supercell has crisp visual radius matching the EF scale
        cell.radius = Math.max(cell.radius, 76.0F + scale.level * 48.0F);
        cell.topHeight = Math.max(cell.topHeight, 66.0F + scale.level * 12.0F);
        cell.mesocycloneStrength = Math.max(cell.mesocycloneStrength, Mth.clamp(0.72F + scale.level * 0.055F, 0.70F, 1.0F));
        cell.rainIntensity = Math.max(cell.rainIntensity, Mth.clamp(0.62F + scale.level * 0.065F, 0.60F, 1.0F));
        return cell;
    }

    public boolean tick(ServerLevel level, int timeMultiplier) {
        int mult = Mth.clamp(timeMultiplier, 1, 60);

        // Verify linked tornado status
        TornadoEntity linkedTornado = resolveLinkedTornado(level);
        if (linkedTornado != null && linkedTornado.isAlive()) {
            this.missingTornadoTicks = 0;
            this.hasTornado = true;
            this.tornadoScaleLevel = linkedTornado.getScale().level;
            if (linkedTornado.isStationary()) {
                this.x = linkedTornado.getX();
                this.z = linkedTornado.getZ();
                this.y = Mth.lerp(0.15, this.y, linkedTornado.getY() + linkedTornado.getScale().height);
            } else {
                float speed = linkedTornado.getScale().moveSpeed;
                this.x += this.moveDirX * speed;
                this.z += this.moveDirZ * speed;
                this.y = Mth.lerp(0.08, this.y, linkedTornado.getY() + linkedTornado.getScale().height);
            }

            if (this.commandLocked) {
                // Hold mature supercell while command-spawned tornado is active
                if (linkedTornado.isDissipating()) {
                    this.commandLocked = false;
                    this.ageTicks = Math.max(this.ageTicks, 0.982F * this.maxLifecycleTicks);
                } else {
                    float targetAge = 0.72F * this.maxLifecycleTicks;
                    this.ageTicks = Mth.lerp(0.02F, this.ageTicks, targetAge);
                }
            } else {
                // Slow/cap natural supercell aging below 0.88 so it never dissipates before its live tornado finishes
                float maxActiveAge = 0.875F * this.maxLifecycleTicks;
                this.ageTicks = Math.min(this.ageTicks + mult * 0.25F, maxActiveAge);
            }
        } else if (this.linkedTornadoUuid != null && this.missingTornadoTicks < MISSING_TORNADO_GRACE_TICKS) {
            // 40-tick reload tolerance so chunk loading on world join doesn't prematurely unlink/dissipate the supercell
            this.missingTornadoTicks++;
        } else {
            this.missingTornadoTicks = 0;
            if (this.hasTornado || this.linkedTornadoUuid != null) {
                this.hasTornado = false;
                this.tornadoScaleLevel = -1;
                this.linkedTornadoUuid = null;
                this.tornadoSpawnCooldown = 600;
                if (this.commandLocked) {
                    // Tornado finished: let paired supercell dissipate smoothly
                    this.commandLocked = false;
                    this.ageTicks = Math.max(this.ageTicks, 0.982F * this.maxLifecycleTicks);
                }
            }

            // Advance lifecycle
            float advance = (this.stage == StormStage.DISSIPATING && this.alreadySpawnedTornado && this.maxStageId == StormStage.SUPERCELL.id)
                    ? Math.max(mult, 8.0F)
                    : mult;
            this.ageTicks += advance;

            // Gentle drift across the sky
            float driftMult = 1.0F + (mult - 1) * 0.12F;
            this.x += this.moveDirX * this.moveSpeed * driftMult;
            this.z += this.moveDirZ * this.moveSpeed * driftMult;
        }

        if (this.tornadoSpawnCooldown > 0) {
            this.tornadoSpawnCooldown--;
        }

        recomputeMetrics();

        // Advance cyclonic rotation smoothly (faster in supercells with strong mesocyclone)
        float rotSpeed = 0.0025F + this.mesocycloneStrength * 0.024F + (this.hasTornado ? 0.014F : 0.0F);
        this.rotationAngle += rotSpeed;
        if (this.rotationAngle > Mth.TWO_PI * 100.0F) {
            this.rotationAngle -= Mth.TWO_PI * 100.0F;
        }

        // Natural tornado spawning inside mature supercells
        if (!this.hasTornado
                && !this.alreadySpawnedTornado
                && this.tornadoSpawnCooldown <= 0
                && this.stage == StormStage.SUPERCELL
                && this.mesocycloneStrength > 0.55F) {
            trySpawnNaturalTornado(level, mult);
        }

        return this.lifecycleProgress < 1.0F;
    }

    private void recomputeMetrics() {
        float rawLife = Mth.clamp(this.ageTicks / (float) Math.max(1, this.maxLifecycleTicks), 0.0F, 1.0F);
        this.lifecycleProgress = rawLife;

        // If this ambient cloud has a lower peak stage (fair-weather cumulus or regular cumulonimbus),
        // map its progress cleanly so it peaks at maxStageId and then transitions smoothly to DISSIPATING.
        if (this.maxStageId < StormStage.SUPERCELL.id) {
            if (rawLife >= 0.85F) {
                this.stage = StormStage.DISSIPATING;
                this.stageProgress = Mth.clamp((rawLife - 0.85F) / 0.15F, 0.0F, 1.0F);
            } else if (this.maxStageId == StormStage.CUMULUS.id) {
                this.stage = StormStage.CUMULUS;
                this.stageProgress = Mth.clamp(rawLife / 0.85F, 0.0F, 1.0F);
            } else {
                // Cumulus (0..0.38) -> Cumulonimbus (0.38..0.85) -> Dissipating (0.85..1.0)
                if (rawLife < 0.38F) {
                    this.stage = StormStage.CUMULUS;
                    this.stageProgress = rawLife / 0.38F;
                } else {
                    this.stage = StormStage.CUMULONIMBUS;
                    this.stageProgress = (rawLife - 0.38F) / 0.47F;
                }
            }
        } else {
            this.stage = StormStage.fromLifecycle(rawLife);
            float span = Math.max(0.001F, this.stage.endFraction - this.stage.startFraction);
            this.stageProgress = Mth.clamp((rawLife - this.stage.startFraction) / span, 0.0F, 1.0F);
        }

        float sp = this.stageProgress;
        float smoothSp = sp * sp * (3.0F - 2.0F * sp);

        switch (this.stage) {
            case CUMULUS -> {
                this.intensity = Mth.lerp(smoothSp, 0.12F, 0.36F);
                this.mesocycloneStrength = 0.0F;
                this.rainIntensity = 0.0F;
                this.radius = Mth.lerp(smoothSp, 34.0F, 64.0F) * this.sizeScale;
                this.topHeight = Mth.lerp(smoothSp, 20.0F, 40.0F) * this.sizeScale;
            }
            case CUMULONIMBUS -> {
                this.intensity = Mth.lerp(smoothSp, 0.36F, 0.72F);
                this.mesocycloneStrength = this.maxStageId >= StormStage.SUPERCELL.id
                        ? Mth.clamp((sp - 0.55F) / 0.45F, 0.0F, 1.0F) * 0.28F
                        : 0.0F;
                this.rainIntensity = Mth.lerp(smoothSp, 0.18F, 0.72F);
                this.radius = Mth.lerp(smoothSp, 64.0F, 118.0F) * this.sizeScale;
                this.topHeight = Mth.lerp(smoothSp, 40.0F, 88.0F) * this.sizeScale;
            }
            case SUPERCELL -> {
                // Bell-like peak in the middle of the supercell phase
                float peakCurve = Mth.sin(Mth.clamp(sp, 0.0F, 1.0F) * Mth.PI);
                float matureRamp = Mth.clamp(sp / 0.25F, 0.0F, 1.0F);
                float lateHold = sp > 0.75F ? Mth.lerp((sp - 0.75F) / 0.25F, 1.0F, 0.72F) : 1.0F;
                this.intensity = Mth.clamp(0.72F + 0.28F * Math.max(peakCurve, matureRamp * 0.75F) * lateHold, 0.65F, 1.0F);
                this.mesocycloneStrength = Mth.clamp(
                        (0.28F + 0.72F * Math.max(peakCurve, matureRamp * 0.80F) * lateHold) * this.peakMesoFactor,
                        0.22F, 1.0F
                );
                this.rainIntensity = Mth.clamp(0.68F + 0.32F * peakCurve, 0.55F, 1.0F);
                this.radius = Mth.lerp(matureRamp, 118.0F, 178.0F) * this.sizeScale;
                this.topHeight = Mth.lerp(matureRamp, 88.0F, 122.0F) * this.sizeScale;
            }
            case DISSIPATING -> {
                float fade = 1.0F - smoothSp;
                float peakScale = this.maxStageId == StormStage.SUPERCELL.id ? 1.0F
                        : (this.maxStageId == StormStage.CUMULONIMBUS.id ? 0.65F : 0.36F);
                this.intensity = Math.max(0.02F, 0.65F * peakScale * fade);
                this.mesocycloneStrength = this.maxStageId == StormStage.SUPERCELL.id ? 0.45F * fade * fade : 0.0F;
                this.rainIntensity = this.maxStageId >= StormStage.CUMULONIMBUS.id ? 0.55F * peakScale * fade : 0.0F;
                float startR = this.maxStageId == StormStage.SUPERCELL.id ? 168.0F
                        : (this.maxStageId == StormStage.CUMULONIMBUS.id ? 105.0F : 58.0F);
                float startH = this.maxStageId == StormStage.SUPERCELL.id ? 105.0F
                        : (this.maxStageId == StormStage.CUMULONIMBUS.id ? 74.0F : 36.0F);
                this.radius = Mth.lerp(smoothSp, startR, 28.0F) * this.sizeScale;
                this.topHeight = Mth.lerp(smoothSp, startH, 12.0F) * this.sizeScale;
            }
        }

        // Preserve enhanced metrics while linked to a high-EF tornado
        if (this.hasTornado && this.tornadoScaleLevel >= 0) {
            float efBoost = this.tornadoScaleLevel / 5.0F;
            this.radius = Math.max(this.radius, 76.0F + this.tornadoScaleLevel * 48.0F);
            this.topHeight = Math.max(this.topHeight, 66.0F + this.tornadoScaleLevel * 12.0F);
            this.mesocycloneStrength = Math.max(this.mesocycloneStrength, 0.68F + efBoost * 0.30F);
            this.rainIntensity = Math.max(this.rainIntensity, 0.60F + efBoost * 0.35F);
            this.intensity = Math.max(this.intensity, 0.80F + efBoost * 0.20F);
        }
    }

    private void trySpawnNaturalTornado(ServerLevel level, int timeMultiplier) {
        // Critical: only spawn when the target chunk is actively entity-ticking so the tornado never spawns frozen/orphaned
        if (!level.isPositionEntityTicking(BlockPos.containing(this.x, 64.0, this.z))) {
            return;
        }

        // Only spawn naturally when a player is within 460 blocks so the spectacle happens near players
        boolean playerNearby = false;
        double rangeSq = 460.0 * 460.0;
        for (var player : level.players()) {
            double dx = player.getX() - this.x;
            double dz = player.getZ() - this.z;
            if (dx * dx + dz * dz <= rangeSq) {
                playerNearby = true;
                break;
            }
        }
        if (!playerNearby) {
            return;
        }

        // Avoid crowding the world with too many simultaneous natural tornadoes
        if (level.getEntities(com.tornadostorm.registry.ModEntities.TORNADO.get(), Entity::isAlive).size() >= 3) {
            return;
        }

        RandomSource rand = level.getRandom();
        // ~0.00022 * mult per tick when mesocyclone > 0.55 => strong chance over the ~6-minute supercell window
        float excess = Mth.clamp((this.mesocycloneStrength - 0.55F) / 0.45F, 0.05F, 1.0F);
        float chance = (0.00018F + excess * 0.00045F) * timeMultiplier;
        if (rand.nextFloat() >= chance) {
            return;
        }

        TornadoScale scale = TornadoScale.byLevel(this.potentialTornadoScale);
        TornadoType type = TornadoType.defaultForScale(scale, rand);
        int durationSec = 95 + scale.level * 22 + rand.nextInt(40);
        Vec3 spawnPos = new Vec3(this.x, Math.max(level.getMinBuildHeight() + 4, this.y - scale.height), this.z);

        TornadoEntity tornado = TornadoEntity.spawnForStorm(level, this, scale, type, spawnPos, durationSec);
        this.linkedTornadoUuid = tornado.getUUID();
        this.hasTornado = true;
        this.tornadoScaleLevel = scale.level;
        this.alreadySpawnedTornado = true;
    }

    private TornadoEntity resolveLinkedTornado(ServerLevel level) {
        if (this.linkedTornadoUuid == null) return null;
        Entity e = level.getEntity(this.linkedTornadoUuid);
        return e instanceof TornadoEntity t ? t : null;
    }

    public void attachTornado(TornadoEntity tornado) {
        this.linkedTornadoUuid = tornado.getUUID();
        this.hasTornado = true;
        this.tornadoScaleLevel = tornado.getScale().level;
        this.alreadySpawnedTornado = true;
    }

    public void forceDissipate() {
        this.commandLocked = false;
        this.ageTicks = Math.max(this.ageTicks, 0.982F * this.maxLifecycleTicks);
        recomputeMetrics();
    }

    public StormSyncPacket.StormSummary toSummary() {
        return new StormSyncPacket.StormSummary(
                this.id,
                this.x,
                this.y,
                this.z,
                this.radius,
                this.topHeight,
                this.stage.id,
                this.stageProgress,
                this.lifecycleProgress,
                this.intensity,
                this.mesocycloneStrength,
                this.rainIntensity,
                this.hasTornado,
                this.tornadoScaleLevel,
                this.moveDirX,
                this.moveDirZ,
                this.rotationAngle
        );
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("Id", this.id);
        tag.putDouble("X", this.x);
        tag.putDouble("Y", this.y);
        tag.putDouble("Z", this.z);
        tag.putFloat("AgeTicks", this.ageTicks);
        tag.putInt("MaxLifecycle", this.maxLifecycleTicks);
        tag.putFloat("MoveDirX", this.moveDirX);
        tag.putFloat("MoveDirZ", this.moveDirZ);
        tag.putFloat("MoveSpeed", this.moveSpeed);
        tag.putFloat("Rotation", this.rotationAngle);
        tag.putInt("MaxStage", this.maxStageId);
        tag.putFloat("SizeScale", this.sizeScale);
        tag.putFloat("PeakMeso", this.peakMesoFactor);
        tag.putInt("PotentialScale", this.potentialTornadoScale);
        tag.putBoolean("CommandLocked", this.commandLocked);
        tag.putBoolean("AlreadySpawnedTornado", this.alreadySpawnedTornado);
        tag.putInt("SpawnCooldown", this.tornadoSpawnCooldown);
        tag.putBoolean("HasTornado", this.hasTornado);
        tag.putInt("TornadoScale", this.tornadoScaleLevel);
        if (this.linkedTornadoUuid != null) {
            tag.putUUID("LinkedTornado", this.linkedTornadoUuid);
        }
        return tag;
    }

    public static StormCell load(CompoundTag tag) {
        int id = tag.getInt("Id");
        double x = tag.getDouble("X");
        double y = tag.getDouble("Y");
        double z = tag.getDouble("Z");
        int maxStage = tag.contains("MaxStage") ? tag.getInt("MaxStage") : StormStage.SUPERCELL.id;
        float dirX = tag.contains("MoveDirX") ? tag.getFloat("MoveDirX") : 1.0F;
        float dirZ = tag.contains("MoveDirZ") ? tag.getFloat("MoveDirZ") : 0.0F;
        float speed = tag.contains("MoveSpeed") ? tag.getFloat("MoveSpeed") : 0.07F;
        float sizeScale = tag.contains("SizeScale") ? tag.getFloat("SizeScale") : 1.0F;
        float peakMeso = tag.contains("PeakMeso") ? tag.getFloat("PeakMeso") : 0.85F;
        int potentialScale = tag.contains("PotentialScale") ? tag.getInt("PotentialScale") : 2;

        StormCell cell = new StormCell(id, x, y, z, StormStage.CUMULUS, maxStage, dirX, dirZ, speed, sizeScale, peakMeso, potentialScale);
        cell.ageTicks = tag.getFloat("AgeTicks");
        cell.maxLifecycleTicks = Math.max(1200, tag.getInt("MaxLifecycle"));
        cell.rotationAngle = tag.getFloat("Rotation");
        cell.commandLocked = tag.getBoolean("CommandLocked");
        cell.alreadySpawnedTornado = tag.getBoolean("AlreadySpawnedTornado");
        cell.tornadoSpawnCooldown = tag.getInt("SpawnCooldown");
        cell.hasTornado = tag.getBoolean("HasTornado");
        cell.tornadoScaleLevel = tag.contains("TornadoScale") ? tag.getInt("TornadoScale") : -1;
        if (tag.hasUUID("LinkedTornado")) {
            cell.linkedTornadoUuid = tag.getUUID("LinkedTornado");
        }
        cell.recomputeMetrics();
        return cell;
    }

    // Getters
    public int getId() { return this.id; }
    public double getX() { return this.x; }
    public double getY() { return this.y; }
    public double getZ() { return this.z; }
    public float getRadius() { return this.radius; }
    public float getTopHeight() { return this.topHeight; }
    public StormStage getStage() { return this.stage; }
    public float getStageProgress() { return this.stageProgress; }
    public float getLifecycleProgress() { return this.lifecycleProgress; }
    public float getIntensity() { return this.intensity; }
    public float getMesocycloneStrength() { return this.mesocycloneStrength; }
    public float getRainIntensity() { return this.rainIntensity; }
    public boolean hasTornado() { return this.hasTornado; }
    public int getTornadoScaleLevel() { return this.tornadoScaleLevel; }
    public float getMoveDirX() { return this.moveDirX; }
    public float getMoveDirZ() { return this.moveDirZ; }
    public float getRotationAngle() { return this.rotationAngle; }
    public boolean isCommandLocked() { return this.commandLocked; }
    public UUID getLinkedTornadoUuid() { return this.linkedTornadoUuid; }
}
