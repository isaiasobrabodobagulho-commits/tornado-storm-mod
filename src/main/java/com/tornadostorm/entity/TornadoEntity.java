package com.tornadostorm.entity;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.registry.ModEntities;
import com.tornadostorm.storm.StormCell;
import com.tornadostorm.storm.StormManager;
import com.tornadostorm.tornado.TornadoScale;
import com.tornadostorm.tornado.TornadoType;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.entity.PartEntity;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.network.NetworkHooks;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Main Tornado Entity v5.0.0 supporting Enhanced Fujita scales EF0 through EF5,
 * 5 funnel morphologies (Rope, Cone, Stovepipe, Wedge, Multi-Vortex),
 * realistic 8-second (160 tick) wall-cloud descent before touchdown suction/destruction,
 * automatic parent Supercell StormCell pairing, and optional 3x3 Forge chunkloading.
 */
public class TornadoEntity extends Entity {

    private static final EntityDataAccessor<Integer> SCALE_LEVEL =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> TORNADO_TYPE =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> MAX_LIFETIME =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> AGE_TICKS =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DESCENT_TICKS =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> PARENT_STORM_ID =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> STATIONARY =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DISSIPATING =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> DISSIPATE_COUNTER =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> FLASH_TICKS =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);

    public static final int FORMATION_TICKS = 160;   // 8 seconds realistic wall-cloud descent to touchdown
    private static final int DISSIPATION_TICKS = 70; // 3.5 seconds smooth natural fade-out
    private static final int FORCED_DISSIPATE_TICKS = 30;

    private final ServerBossEvent alertBar = new ServerBossEvent(
            Component.literal("Tornado"),
            BossEvent.BossBarColor.WHITE,
            BossEvent.BossBarOverlay.PROGRESS
    );

    private ChunkPos forcedCenterChunk = null;
    private float moveAngle;
    private float angleDrift;
    private int serverAgeTicks = 0;
    private float clientSmoothAge = -1.0F;
    private int cachedNearbyDebris = 0;
    private int debrisCountCooldown = 0;

    // Smooth client position interpolation (fixes 10Hz teleport stutter)
    private int lerpSteps = 0;
    private double lerpX, lerpY, lerpZ;

    public TornadoEntity(EntityType<? extends TornadoEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.noCulling = true;
        this.moveAngle = this.random.nextFloat() * Mth.TWO_PI;
        this.angleDrift = (this.random.nextFloat() - 0.5F) * 0.012F;
    }

    public static TornadoEntity spawn(ServerLevel level, TornadoScale scale, Vec3 pos, int durationSeconds, boolean stationary) {
        TornadoType defaultType = TornadoType.defaultForScale(scale, level.getRandom());
        return spawn(level, scale, defaultType, pos, durationSeconds, stationary);
    }

    public static TornadoEntity spawn(
            ServerLevel level,
            TornadoScale scale,
            TornadoType type,
            Vec3 pos,
            int durationSeconds,
            boolean stationary
    ) {
        TornadoEntity tornado = createInternal(level, scale, type, pos, durationSeconds, stationary, -1);
        level.addFreshEntity(tornado);

        // Automatically pair with a live SUPERCELL StormCell above the tornado so Doppler radar & sky clouds unify
        if (StormManager.supportsStorms(level)) {
            StormCell pairedStorm = StormManager.get(level).createStormForTornado(level, tornado);
            tornado.setParentStormId(pairedStorm.getId());
        }
        return tornado;
    }

    /**
     * Spawns a tornado organically underneath an existing mature Supercell StormCell.
     */
    public static TornadoEntity spawnForStorm(
            ServerLevel level,
            StormCell storm,
            TornadoScale scale,
            TornadoType type,
            Vec3 pos,
            int durationSeconds
    ) {
        TornadoEntity tornado = createInternal(level, scale, type, pos, durationSeconds, false, storm.getId());
        tornado.moveAngle = (float) Math.atan2(storm.getMoveDirZ(), storm.getMoveDirX());
        level.addFreshEntity(tornado);
        return tornado;
    }

    private static TornadoEntity createInternal(
            ServerLevel level,
            TornadoScale scale,
            TornadoType type,
            Vec3 pos,
            int durationSeconds,
            boolean stationary,
            int parentStormId
    ) {
        TornadoEntity tornado = new TornadoEntity(ModEntities.TORNADO.get(), level);
        double groundY = findSafeGroundY(level, pos.x, pos.y, pos.z);
        tornado.setPos(pos.x, groundY, pos.z);
        tornado.setScale(scale);
        tornado.setTornadoType(type != null ? type : TornadoType.defaultForScale(scale, level.getRandom()));
        tornado.setMaxLifetime(Math.max(FORMATION_TICKS + 120, durationSeconds * 20));
        tornado.setStationary(stationary);
        tornado.setParentStormId(parentStormId);
        return tornado;
    }

    private static double findSafeGroundY(Level level, double x, double fallbackY, double z) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!level.isLoaded(new BlockPos(bx, Mth.floor(fallbackY), bz))) {
            return fallbackY;
        }
        int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
        if (surface <= level.getMinBuildHeight() + 1) {
            return fallbackY;
        }
        return surface;
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(SCALE_LEVEL, TornadoScale.EF2.level);
        this.entityData.define(TORNADO_TYPE, TornadoType.CONE.id);
        this.entityData.define(MAX_LIFETIME, 2400);
        this.entityData.define(AGE_TICKS, 0);
        this.entityData.define(DESCENT_TICKS, 0);
        this.entityData.define(PARENT_STORM_ID, -1);
        this.entityData.define(STATIONARY, false);
        this.entityData.define(DISSIPATING, false);
        this.entityData.define(DISSIPATE_COUNTER, 0);
        this.entityData.define(FLASH_TICKS, 0);
    }

    public TornadoScale getScale() {
        return TornadoScale.byLevel(this.entityData.get(SCALE_LEVEL));
    }

    public void setScale(TornadoScale scale) {
        this.entityData.set(SCALE_LEVEL, scale.level);
    }

    public TornadoType getTornadoType() {
        return TornadoType.byId(this.entityData.get(TORNADO_TYPE));
    }

    public void setTornadoType(TornadoType type) {
        this.entityData.set(TORNADO_TYPE, (type != null ? type : TornadoType.CONE).id);
    }

    public int getParentStormId() {
        return this.entityData.get(PARENT_STORM_ID);
    }

    public void setParentStormId(int stormId) {
        this.entityData.set(PARENT_STORM_ID, stormId);
    }

    public float getMoveAngle() {
        return this.moveAngle;
    }

    public int getMaxLifetime() {
        return this.entityData.get(MAX_LIFETIME);
    }

    public void setMaxLifetime(int ticks) {
        this.entityData.set(MAX_LIFETIME, Math.max(FORMATION_TICKS + 40, ticks));
    }

    public int getAgeTicks() {
        return this.level().isClientSide ? this.entityData.get(AGE_TICKS) : this.serverAgeTicks;
    }

    public float getSmoothAge(float partialTick) {
        if (!this.level().isClientSide) {
            return this.serverAgeTicks + partialTick;
        }
        if (this.clientSmoothAge < 0.0F) {
            this.clientSmoothAge = this.entityData.get(AGE_TICKS);
        }
        return this.clientSmoothAge + partialTick;
    }

    public boolean isStationary() {
        return this.entityData.get(STATIONARY);
    }

    public void setStationary(boolean stationary) {
        this.entityData.set(STATIONARY, stationary);
    }

    public boolean isDissipating() {
        return this.entityData.get(DISSIPATING);
    }

    public int getDissipateCounter() {
        return this.entityData.get(DISSIPATE_COUNTER);
    }

    public int getFlashTicks() {
        return this.entityData.get(FLASH_TICKS);
    }

    public void startDissipating() {
        if (!this.isDissipating()) {
            this.entityData.set(DISSIPATING, true);
            this.entityData.set(DISSIPATE_COUNTER, 0);
            if (this.level() instanceof ServerLevel sl && StormManager.supportsStorms(sl)) {
                StormManager.get(sl).notifyTornadoCleared(sl, this);
            }
        }
    }

    /**
     * Smooth, responsive 0..1 funnel descent progress over FORMATION_TICKS (160 ticks / 8 seconds):
     * 0.0 = funnel emerging from wall cloud (already clearly visible by ~0.5-1.0s),
     * >= 0.78 = ground contact / touchdown, 1.0 = full mature vortex.
     */
    public float getDescentProgress(float partialTick) {
        float rawTicks;
        if (!this.level().isClientSide) {
            rawTicks = Math.min(FORMATION_TICKS, this.serverAgeTicks + partialTick);
        } else {
            rawTicks = Mth.clamp(getSmoothAge(partialTick), 0.0F, (float) FORMATION_TICKS);
        }
        float t = Mth.clamp(rawTicks / (float) FORMATION_TICKS, 0.0F, 1.0F);
        // Gentle ease-out quadratic blend: immediate emergence from wall cloud, smooth touchdown near t~0.72 (descent~0.78)
        return Mth.clamp(t * (1.35F - 0.35F * t), 0.0F, 1.0F);
    }

    /**
     * Smooth 0..1 intensity multiplier for formation visibility and fade-out dissipation.
     */
    public float getVisualStrength(float partialTick) {
        float age = getSmoothAge(partialTick);
        // Funnel becomes clearly visible quickly in the wall cloud while descending over 160 ticks
        float formationT = Mth.clamp(age / (float) FORMATION_TICKS, 0.0F, 1.0F);
        float formation = Mth.lerp(formationT * (2.0F - formationT), 0.14F, 1.0F);

        int maxLife = getMaxLifetime();
        float remaining = maxLife - age;
        float fade = remaining < DISSIPATION_TICKS
                ? Mth.clamp(remaining / (float) DISSIPATION_TICKS, 0.0F, 1.0F)
                : 1.0F;
        if (isDissipating()) {
            float forcedFade = Mth.clamp(1.0F - (getDissipateCounter() + partialTick) / (float) FORCED_DISSIPATE_TICKS, 0.0F, 1.0F);
            fade = Math.min(fade, forcedFade);
        }
        return formation * fade;
    }

    /**
     * Computes morphology-aware funnel radius at normalized height t in [0, 1].
     */
    public float getFunnelRadiusAt(float t) {
        return getScale().getFunnelRadiusAt(t, getTornadoType());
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

        if (this.level().isClientSide) {
            clientTick();
            return;
        }

        this.serverAgeTicks++;
        if (this.serverAgeTicks == 1 || this.serverAgeTicks % 10 == 0) {
            this.entityData.set(AGE_TICKS, this.serverAgeTicks);
        }
        if (this.serverAgeTicks <= FORMATION_TICKS && (this.serverAgeTicks == 1 || this.serverAgeTicks % 4 == 0 || this.serverAgeTicks == FORMATION_TICKS)) {
            this.entityData.set(DESCENT_TICKS, Math.min(FORMATION_TICKS, this.serverAgeTicks));
        }

        int flash = getFlashTicks();
        if (flash > 0) {
            this.entityData.set(FLASH_TICKS, flash - 1);
        }

        if (isDissipating()) {
            int dc = getDissipateCounter() + 1;
            this.entityData.set(DISSIPATE_COUNTER, dc);
            if (dc >= FORCED_DISSIPATE_TICKS) {
                this.discard();
                return;
            }
        } else if (this.serverAgeTicks >= getMaxLifetime()) {
            this.discard();
            return;
        }

        float strength = getVisualStrength(0.0F);
        float descent = getDescentProgress(0.0F);

        if (!isStationary() && strength > 0.15F) {
            updateMovement();
        }

        // Only engage strong ground suction & block ripping once funnel nears touchdown (descent >= 0.78)
        if (descent >= 0.78F && strength > 0.20F) {
            float touchdownPower = Mth.clamp((descent - 0.78F) / 0.22F, 0.20F, 1.0F);
            pullNearbyEntities(strength * touchdownPower);
        }

        if (descent >= 0.78F
                && TornadoPerformance.isGriefingEnabled()
                && strength > 0.45F
                && !isDissipating()
                && this.level().getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                && ForgeEventFactory.getMobGriefingEvent(this.level(), this)) {
            float touchdownPower = Mth.clamp((descent - 0.78F) / 0.22F, 0.25F, 1.0F);
            ripBlocksAndSpawnDebris(strength * touchdownPower);
        }

        if (!isDissipating() && strength > 0.55F && this.level() instanceof ServerLevel serverLevel) {
            maybeStrikeLightning(serverLevel);
        }

        if (this.level() instanceof ServerLevel serverLevel) {
            if (this.tickCount == 1 || this.tickCount % 10 == 0) {
                updateChunkLoading(serverLevel);
                updateAlertBar(serverLevel, this.serverAgeTicks);
            }
        }
    }

    private void updateChunkLoading(ServerLevel serverLevel) {
        if (!TornadoPerformance.isChunkLoaderEnabled()) {
            releaseForcedChunks(serverLevel);
            return;
        }
        ChunkPos current = this.chunkPosition();
        if (current.equals(this.forcedCenterChunk)) {
            return;
        }

        ChunkPos oldCenter = this.forcedCenterChunk;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int cx = current.x + dx;
                int cz = current.z + dz;
                if (oldCenter == null || Math.abs(cx - oldCenter.x) > 1 || Math.abs(cz - oldCenter.z) > 1) {
                    ForgeChunkManager.forceChunk(serverLevel, TornadoStormMod.MOD_ID, this, cx, cz, true, true);
                }
            }
        }
        if (oldCenter != null) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int ox = oldCenter.x + dx;
                    int oz = oldCenter.z + dz;
                    if (Math.abs(ox - current.x) > 1 || Math.abs(oz - current.z) > 1) {
                        ForgeChunkManager.forceChunk(serverLevel, TornadoStormMod.MOD_ID, this, ox, oz, false, true);
                    }
                }
            }
        }
        this.forcedCenterChunk = current;
    }

    public void releaseForcedChunks(ServerLevel serverLevel) {
        if (this.forcedCenterChunk != null) {
            ChunkPos old = this.forcedCenterChunk;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    ForgeChunkManager.forceChunk(serverLevel, TornadoStormMod.MOD_ID, this, old.x + dx, old.z + dz, false, true);
                }
            }
            this.forcedCenterChunk = null;
        }
    }

    private void updateAlertBar(ServerLevel serverLevel, int age) {
        TornadoScale scale = getScale();
        TornadoType type = getTornadoType();
        this.alertBar.setName(Component.literal("⚠ ALERTA DE TORNADO ")
                .withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD)
                .append(Component.literal(scale.code + " " + type.label + " — " + scale.label)
                        .withStyle(scale.color, ChatFormatting.BOLD))
                .append(Component.literal(" (" + scale.windSpeed + ")")
                        .withStyle(ChatFormatting.GRAY)));
        this.alertBar.setColor(switch (scale) {
            case EF0 -> BossEvent.BossBarColor.BLUE;
            case EF1 -> BossEvent.BossBarColor.GREEN;
            case EF2, EF3 -> BossEvent.BossBarColor.YELLOW;
            case EF4 -> BossEvent.BossBarColor.RED;
            case EF5 -> BossEvent.BossBarColor.PURPLE;
        });
        float remaining = 1.0F - Mth.clamp((float) age / (float) Math.max(1, getMaxLifetime()), 0.0F, 1.0F);
        this.alertBar.setProgress(isDissipating()
                ? Math.max(0.0F, 1.0F - getDissipateCounter() / (float) FORCED_DISSIPATE_TICKS)
                : remaining);
        this.alertBar.setDarkenScreen(TornadoPerformance.isEffectsEnabled() && scale.level >= 3);

        double alertRange = 95.0 + scale.level * 36.0;
        double alertRangeSq = alertRange * alertRange;

        Set<ServerPlayer> inRange = new HashSet<>();
        for (ServerPlayer player : serverLevel.players()) {
            double dx = player.getX() - this.getX();
            double dz = player.getZ() - this.getZ();
            if (dx * dx + dz * dz <= alertRangeSq) {
                inRange.add(player);
                this.alertBar.addPlayer(player);
            }
        }
        for (ServerPlayer tracked : List.copyOf(this.alertBar.getPlayers())) {
            if (!inRange.contains(tracked)) {
                this.alertBar.removePlayer(tracked);
            }
        }
    }

    @Override
    public void remove(RemovalReason reason) {
        this.alertBar.removeAllPlayers();
        if (this.level() instanceof ServerLevel serverLevel) {
            releaseForcedChunks(serverLevel);
        }
        super.remove(reason);
    }

    private void updateMovement() {
        TornadoScale scale = getScale();

        // Follow parent Supercell StormCell if linked so funnel stays centered under its wall cloud & Hook Echo
        int stormId = getParentStormId();
        if (stormId >= 0 && this.level() instanceof ServerLevel serverLevel && StormManager.supportsStorms(serverLevel)) {
            StormCell parent = StormManager.get(serverLevel).getStormById(stormId);
            if (parent != null) {
                // Subtle natural wobble underneath the mesocyclone center
                double wobbleAng = this.serverAgeTicks * 0.035;
                double targetX = parent.getX() + Math.cos(wobbleAng) * 1.6;
                double targetZ = parent.getZ() + Math.sin(wobbleAng) * 1.6;
                double nextX = Mth.lerp(0.18, this.getX(), targetX);
                double nextZ = Mth.lerp(0.18, this.getZ(), targetZ);
                double targetY = findSafeGroundY(this.level(), nextX, this.getY(), nextZ);
                double smoothY = Mth.lerp(0.18, this.getY(), targetY);
                this.setPos(nextX, smoothY, nextZ);
                return;
            }
        }

        if (this.tickCount % 40 == 0) {
            this.angleDrift = (this.random.nextFloat() - 0.5F) * 0.018F;
        }
        this.moveAngle += this.angleDrift;

        double dx = Math.cos(this.moveAngle) * scale.moveSpeed;
        double dz = Math.sin(this.moveAngle) * scale.moveSpeed;
        double nextX = this.getX() + dx;
        double nextZ = this.getZ() + dz;

        double targetY = findSafeGroundY(this.level(), nextX, this.getY(), nextZ);
        double smoothY = Mth.lerp(0.18, this.getY(), targetY);

        this.setPos(nextX, smoothY, nextZ);
    }

    private void pullNearbyEntities(float strength) {
        TornadoScale scale = getScale();
        TornadoType type = getTornadoType();
        double radius = scale.pullRadius * type.pullRadiusMult * strength;
        double maxHeight = scale.height * 0.88;

        AABB area = new AABB(
                this.getX() - radius, this.getY() - 4.0, this.getZ() - radius,
                this.getX() + radius, this.getY() + maxHeight, this.getZ() + radius
        );

        List<Entity> targets = this.level().getEntities(this, area, entity -> {
            if (entity instanceof TornadoEntity
                    || entity instanceof DebrisBlockEntity
                    || entity instanceof HangingEntity
                    || entity instanceof Marker
                    || entity instanceof Display
                    || entity instanceof AreaEffectCloud
                    || entity instanceof LightningBolt
                    || entity instanceof PartEntity<?>) {
                return false;
            }
            if (entity.isPassenger()) {
                return false;
            }
            if (entity instanceof Player player) {
                if (player.isSpectator()) return false;
                if (player.isCreative() && player.getAbilities().flying) return false;
            }
            return entity.isAlive();
        });

        boolean markHurtThisTick = (this.tickCount % 2 == 0);

        for (Entity target : targets) {
            double relX = target.getX() - this.getX();
            double relZ = target.getZ() - this.getZ();
            double relY = target.getY() - this.getY();
            double horizDist = Math.hypot(relX, relZ);

            if (horizDist > radius) {
                continue;
            }

            float heightRatio = Mth.clamp((float) (relY / maxHeight), 0.0F, 1.0F);
            float coreRadius = getFunnelRadiusAt(heightRatio) * 0.85F;

            double proximity = 1.0 - (horizDist / radius);
            double factor = proximity * proximity * strength;
            double massMult = (target instanceof ItemEntity) ? 1.45 : (target instanceof LivingEntity ? 1.0 : 1.15);

            double nx;
            double nz;
            if (horizDist < 0.05) {
                double ang = this.random.nextDouble() * Mth.TWO_PI;
                nx = Math.cos(ang);
                nz = Math.sin(ang);
            } else {
                nx = relX / horizDist;
                nz = relZ / horizDist;
            }

            double tx = -nz;
            double tz = nx;

            double radialDir = horizDist > coreRadius ? -1.0 : 0.45;
            double radialForce = scale.pullStrength * factor * massMult * radialDir;
            double swirlForce = scale.swirlStrength * factor * massMult;

            double liftFactor = Math.max(0.0, 1.0 - Math.abs(horizDist - coreRadius) / Math.max(4.0, radius * 0.65));
            double ceilingDamp = relY > maxHeight * 0.72 ? -0.04 : 1.0;
            double liftForce = scale.liftStrength * liftFactor * strength * massMult * ceilingDamp;

            Vec3 current = target.getDeltaMovement();
            double vx = Mth.clamp(current.x + nx * radialForce + tx * swirlForce, -1.75, 1.75);
            double vy = Mth.clamp(current.y + liftForce, -1.2, 1.15);
            double vz = Mth.clamp(current.z + nz * radialForce + tz * swirlForce, -1.75, 1.75);

            target.setDeltaMovement(vx, vy, vz);
            if (markHurtThisTick || target instanceof Player) {
                target.hurtMarked = true;
            }

            if (scale.level <= 1 && target.fallDistance > 4.0F) {
                target.fallDistance = 4.0F;
            }
        }
    }

    private void ripBlocksAndSpawnDebris(float strength) {
        TornadoScale scale = getScale();
        TornadoType type = getTornadoType();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();

        if (quality == TornadoPerformance.Quality.LOW && (this.tickCount % 2 != 0)) {
            return;
        }

        int maxDebris = Math.min(scale.idealDebrisCount, quality.maxDebrisPerTornado);
        if (this.debrisCountCooldown <= 0) {
            this.cachedNearbyDebris = countNearbyDebris(scale.topRadius * type.topRadiusMult + 14.0);
            this.debrisCountCooldown = 10;
        } else {
            this.debrisCountCooldown--;
        }

        int attempts = Math.max(1, scale.blocksPerTick);
        double ripRadius = Math.max(2.0, scale.baseRadius * Mth.clamp(type.baseRadiusMult, 0.70F, 1.65F) * 1.45 * strength);

        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
        int baseBlockY = Mth.floor(this.getY());
        for (int i = 0; i < attempts; i++) {
            double angle = this.random.nextDouble() * Mth.TWO_PI;
            double dist = Math.sqrt(this.random.nextDouble()) * ripRadius;
            int bx = Mth.floor(this.getX() + Math.cos(angle) * dist);
            int bz = Mth.floor(this.getZ() + Math.sin(angle) * dist);

            mutablePos.set(bx, baseBlockY, bz);
            if (!this.level().isLoaded(mutablePos)) {
                continue;
            }

            int topY = this.level().getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz) - 1;
            int minY = baseBlockY - 1;
            int maxY = Math.min(topY, baseBlockY + 10 + scale.level * 3);
            if (maxY < minY) {
                continue;
            }

            int by = maxY - this.random.nextInt(Math.min(5, Math.max(1, maxY - minY + 1)));
            mutablePos.set(bx, by, bz);

            BlockState state = this.level().getBlockState(mutablePos);
            if (!canRipBlock(state, mutablePos, scale)) {
                continue;
            }

            this.level().setBlock(mutablePos, Blocks.AIR.defaultBlockState(), 3);

            if (this.cachedNearbyDebris < maxDebris && this.random.nextFloat() < 0.42F) {
                DebrisBlockEntity debris = DebrisBlockEntity.create(
                        this.level(), this, state,
                        bx + 0.5, by + 0.5, bz + 0.5,
                        (float) Math.max(1.2, dist)
                );
                this.level().addFreshEntity(debris);
                this.cachedNearbyDebris++;
            }
        }
    }

    private boolean canRipBlock(BlockState state, BlockPos pos, TornadoScale scale) {
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        if (state.is(Blocks.BEDROCK) || state.is(Blocks.OBSIDIAN) || state.is(Blocks.CRYING_OBSIDIAN)
                || state.is(Blocks.BARRIER) || state.is(Blocks.COMMAND_BLOCK)
                || state.is(Blocks.CHAIN_COMMAND_BLOCK) || state.is(Blocks.REPEATING_COMMAND_BLOCK)
                || state.is(Blocks.END_PORTAL_FRAME) || state.is(Blocks.END_PORTAL)
                || state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.REINFORCED_DEEPSLATE)) {
            return false;
        }
        if (state.hasBlockEntity()) {
            return false;
        }
        float destroySpeed = state.getDestroySpeed(this.level(), pos);
        if (destroySpeed < 0.0F) {
            return false;
        }
        return destroySpeed <= scale.maxDestroySpeed;
    }

    private int countNearbyDebris(double radius) {
        AABB box = new AABB(
                this.getX() - radius, this.getY() - 8.0, this.getZ() - radius,
                this.getX() + radius, this.getY() + getScale().height + 16.0, this.getZ() + radius
        );
        return this.level().getEntitiesOfClass(DebrisBlockEntity.class, box).size();
    }

    private void maybeStrikeLightning(ServerLevel serverLevel) {
        TornadoScale scale = getScale();
        if (scale.lightningChance <= 0.0F) return;

        if (this.random.nextFloat() < scale.lightningChance) {
            double ang = this.random.nextDouble() * Mth.TWO_PI;
            double dist = scale.baseRadius + this.random.nextDouble() * (scale.wallCloudRadius * 0.55);
            double lx = this.getX() + Math.cos(ang) * dist;
            double lz = this.getZ() + Math.sin(ang) * dist;
            double ly = findSafeGroundY(serverLevel, lx, this.getY(), lz);

            LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(serverLevel);
            if (bolt != null) {
                bolt.moveTo(lx, ly, lz);
                bolt.setVisualOnly(true);
                serverLevel.addFreshEntity(bolt);
                this.entityData.set(FLASH_TICKS, 6);
            }
        }
    }

    private void clientTick() {
        if (this.lerpSteps > 0) {
            double nx = this.getX() + (this.lerpX - this.getX()) / this.lerpSteps;
            double ny = this.getY() + (this.lerpY - this.getY()) / this.lerpSteps;
            double nz = this.getZ() + (this.lerpZ - this.getZ()) / this.lerpSteps;
            this.lerpSteps--;
            this.setPos(nx, ny, nz);
        }

        int syncedAge = this.entityData.get(AGE_TICKS);
        if (this.clientSmoothAge < 0.0F || Math.abs(this.clientSmoothAge - syncedAge) > 12.0F) {
            this.clientSmoothAge = syncedAge;
        } else {
            this.clientSmoothAge += 1.0F;
        }

        if (!TornadoPerformance.isEffectsEnabled()) {
            return;
        }

        float strength = getVisualStrength(0.0F);
        if (strength <= 0.08F) return;

        float descent = getDescentProgress(0.0F);
        TornadoScale scale = getScale();
        TornadoType type = getTornadoType();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();

        // Only kick up swirling ground terrain dust once funnel approaches touchdown (descent >= 0.70)
        if (descent >= 0.70F) {
            float dustScale = Mth.clamp((descent - 0.70F) / 0.30F, 0.0F, 1.0F);
            BlockPos groundPos = BlockPos.containing(this.getX(), this.getY() - 0.5, this.getZ());
            BlockState groundState = this.level().getBlockState(groundPos);
            if (groundState.isAir()
                    || !groundState.getFluidState().isEmpty()
                    || groundState.getRenderShape() != RenderShape.MODEL) {
                groundState = Blocks.DIRT.defaultBlockState();
            }

            int dustCount = Math.max(1, Math.round((quality.particleMultiplier + (scale.level >= 3 ? 2 : 0)) * dustScale));
            double baseR = scale.baseRadius * Mth.clamp(type.baseRadiusMult, 0.65F, 1.75F);
            for (int i = 0; i < dustCount; i++) {
                double angle = this.random.nextDouble() * Mth.TWO_PI;
                double r = baseR * (0.55 + this.random.nextDouble() * 1.15) * strength;
                double px = this.getX() + Math.cos(angle) * r;
                double py = this.getY() + 0.25 + this.random.nextDouble() * (2.6 + scale.level * 0.9);
                double pz = this.getZ() + Math.sin(angle) * r;

                double swirlSpeed = 0.24 + scale.level * 0.08;
                double vx = -Math.sin(angle) * swirlSpeed;
                double vz = Math.cos(angle) * swirlSpeed;
                double vy = 0.16 + this.random.nextDouble() * 0.20;

                this.level().addParticle(new BlockParticleOption(ParticleTypes.BLOCK, groundState), px, py, pz, vx, vy, vz);
            }
        }

        // Deep low-frequency storm rumble at vortex base
        if (scale.level >= 2 && this.tickCount % 32 == 0) {
            float vol = (0.45F + scale.level * 0.16F) * strength * (0.35F + 0.65F * descent);
            this.level().playLocalSound(
                    this.getX(), this.getY() + 8.0, this.getZ(),
                    SoundEvents.ENDER_DRAGON_FLAP, SoundSource.WEATHER,
                    vol, Mth.clamp(0.42F + (5 - scale.level) * 0.04F, 0.38F, 0.65F), false
            );
        }
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains("Scale")) {
            setScale(TornadoScale.byLevel(tag.getInt("Scale")));
        }
        if (tag.contains("TornadoType")) {
            setTornadoType(TornadoType.byId(tag.getInt("TornadoType")));
        } else {
            setTornadoType(TornadoType.defaultForScale(getScale(), this.random));
        }
        if (tag.contains("MaxLifetime")) {
            setMaxLifetime(tag.getInt("MaxLifetime"));
        }
        if (tag.contains("AgeTicks")) {
            this.serverAgeTicks = tag.getInt("AgeTicks");
            this.entityData.set(AGE_TICKS, this.serverAgeTicks);
        }
        if (tag.contains("DescentTicks")) {
            this.entityData.set(DESCENT_TICKS, Mth.clamp(tag.getInt("DescentTicks"), 0, FORMATION_TICKS));
        } else {
            this.entityData.set(DESCENT_TICKS, Math.min(FORMATION_TICKS, this.serverAgeTicks));
        }
        if (tag.contains("ParentStormId")) {
            setParentStormId(tag.getInt("ParentStormId"));
        }
        setStationary(tag.getBoolean("Stationary"));
        this.moveAngle = tag.getFloat("MoveAngle");
        if (tag.contains("AngleDrift")) {
            this.angleDrift = tag.getFloat("AngleDrift");
        }
        if (tag.getBoolean("Dissipating")) {
            this.entityData.set(DISSIPATING, true);
            this.entityData.set(DISSIPATE_COUNTER, tag.getInt("DissipateCounter"));
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("Scale", getScale().level);
        tag.putInt("TornadoType", getTornadoType().id);
        tag.putInt("MaxLifetime", getMaxLifetime());
        tag.putInt("AgeTicks", this.serverAgeTicks);
        tag.putInt("DescentTicks", Math.min(FORMATION_TICKS, this.serverAgeTicks));
        tag.putInt("ParentStormId", getParentStormId());
        tag.putBoolean("Stationary", isStationary());
        tag.putFloat("MoveAngle", this.moveAngle);
        tag.putFloat("AngleDrift", this.angleDrift);
        tag.putBoolean("Dissipating", isDissipating());
        tag.putInt("DissipateCounter", getDissipateCounter());
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        return NetworkHooks.getEntitySpawningPacket(this);
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        TornadoScale s = getScale();
        TornadoType t = getTornadoType();
        double r = Math.max(s.wallCloudRadius, s.topRadius * t.topRadiusMult) + 16.0;
        return new AABB(
                this.getX() - r, this.getY() - 8.0, this.getZ() - r,
                this.getX() + r, this.getY() + s.height + 32.0, this.getZ() + r
        );
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        // Rendered via TornadoSkyRenderer unified pipeline; keep EntityRenderer disabled
        return false;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }
}
