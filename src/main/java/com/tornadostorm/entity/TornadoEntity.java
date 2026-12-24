package com.tornadostorm.entity;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.registry.ModEntities;
import com.tornadostorm.tornado.TornadoScale;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.network.NetworkHooks;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Main Tornado Entity supporting Enhanced Fujita scales EF0 through EF5.
 * Acts as a live 3x3 Forge chunkloader while active so it continues moving and remains
 * visible from hundreds of blocks away.
 */
public class TornadoEntity extends Entity {

    private static final EntityDataAccessor<Integer> SCALE_LEVEL =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> MAX_LIFETIME =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> AGE_TICKS =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> STATIONARY =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DISSIPATING =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> FLASH_TICKS =
            SynchedEntityData.defineId(TornadoEntity.class, EntityDataSerializers.INT);

    private static final int FORMATION_TICKS = 60;   // 3 seconds smooth touchdown
    private static final int DISSIPATION_TICKS = 70; // 3.5 seconds smooth fade-out

    private final ServerBossEvent alertBar = new ServerBossEvent(
            Component.literal("Tornado"),
            BossEvent.BossBarColor.WHITE,
            BossEvent.BossBarOverlay.PROGRESS
    );

    private ChunkPos forcedCenterChunk = null;
    private float moveAngle;
    private float angleDrift;
    private int dissipateCounter = 0;

    public TornadoEntity(EntityType<? extends TornadoEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.noCulling = true;
        this.moveAngle = this.random.nextFloat() * Mth.TWO_PI;
        this.angleDrift = (this.random.nextFloat() - 0.5F) * 0.012F;
    }

    public static TornadoEntity spawn(ServerLevel level, TornadoScale scale, Vec3 pos, int durationSeconds, boolean stationary) {
        TornadoEntity tornado = new TornadoEntity(ModEntities.TORNADO.get(), level);
        double groundY = findSafeGroundY(level, pos.x, pos.y, pos.z);
        tornado.setPos(pos.x, groundY, pos.z);
        tornado.setScale(scale);
        tornado.setMaxLifetime(Math.max(200, durationSeconds * 20));
        tornado.setStationary(stationary);
        level.addFreshEntity(tornado);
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
        this.entityData.define(MAX_LIFETIME, 2400); // default 120 seconds
        this.entityData.define(AGE_TICKS, 0);
        this.entityData.define(STATIONARY, false);
        this.entityData.define(DISSIPATING, false);
        this.entityData.define(FLASH_TICKS, 0);
    }

    public TornadoScale getScale() {
        return TornadoScale.byLevel(this.entityData.get(SCALE_LEVEL));
    }

    public void setScale(TornadoScale scale) {
        this.entityData.set(SCALE_LEVEL, scale.level);
    }

    public int getMaxLifetime() {
        return this.entityData.get(MAX_LIFETIME);
    }

    public void setMaxLifetime(int ticks) {
        this.entityData.set(MAX_LIFETIME, Math.max(120, ticks));
    }

    public int getAgeTicks() {
        return this.entityData.get(AGE_TICKS);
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

    public int getFlashTicks() {
        return this.entityData.get(FLASH_TICKS);
    }

    public void startDissipating() {
        if (!this.isDissipating()) {
            this.entityData.set(DISSIPATING, true);
            this.dissipateCounter = 0;
        }
    }

    /**
     * Smooth 0..1 intensity multiplier for touchdown formation and fade-out dissipation.
     */
    public float getVisualStrength(float partialTick) {
        float age = getAgeTicks() + partialTick;
        float formation = Mth.clamp(age / (float) FORMATION_TICKS, 0.05F, 1.0F);
        int maxLife = getMaxLifetime();
        float remaining = maxLife - age;
        float fade = remaining < DISSIPATION_TICKS
                ? Mth.clamp(remaining / (float) DISSIPATION_TICKS, 0.0F, 1.0F)
                : 1.0F;
        if (isDissipating()) {
            float forcedFade = Mth.clamp(1.0F - (this.dissipateCounter + partialTick) / 30.0F, 0.0F, 1.0F);
            fade = Math.min(fade, forcedFade);
        }
        return formation * fade;
    }

    /**
     * Computes funnel radius at normalized height t in [0, 1].
     */
    public float getFunnelRadiusAt(float t) {
        TornadoScale s = getScale();
        // Curved exponential flare: tight lower funnel expanding gracefully into wall cloud
        float curve = (float) Math.pow(Mth.clamp(t, 0.0F, 1.0F), 1.65);
        return Mth.lerp(curve, s.baseRadius, s.topRadius);
    }

    @Override
    public void tick() {
        super.tick();

        if (this.level().isClientSide) {
            clientTick();
            return;
        }

        int age = getAgeTicks() + 1;
        this.entityData.set(AGE_TICKS, age);

        int flash = getFlashTicks();
        if (flash > 0) {
            this.entityData.set(FLASH_TICKS, flash - 1);
        }

        if (isDissipating()) {
            this.dissipateCounter++;
            if (this.dissipateCounter >= 30) {
                this.discard();
                return;
            }
        } else if (age >= getMaxLifetime()) {
            this.discard();
            return;
        }

        float strength = getVisualStrength(0.0F);

        // 1. Move smoothly across terrain
        if (!isStationary() && strength > 0.25F) {
            updateMovement();
        }

        // 2. Pull entities in spiral vortex (every tick for smooth physics)
        if (strength > 0.2F) {
            pullNearbyEntities(strength);
        }

        // 3. Rip blocks & spawn lightweight orbiting debris
        if (TornadoPerformance.isGriefingEnabled() && strength > 0.45F && !isDissipating()) {
            ripBlocksAndSpawnDebris(strength);
        }

        // 4. Occasional storm lightning on EF2-EF5
        if (!isDissipating() && strength > 0.6F && this.level() instanceof ServerLevel serverLevel) {
            maybeStrikeLightning(serverLevel);
        }

        // 5. Update weather alert bar & chunkloader tickets (every 10 ticks)
        if (this.level() instanceof ServerLevel serverLevel) {
            if (this.tickCount == 1 || this.tickCount % 10 == 0) {
                updateChunkLoading(serverLevel);
                updateAlertBar(serverLevel, age);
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

        // Release old 3x3 chunks not in new 3x3, and force new 3x3 chunks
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
        this.alertBar.setName(Component.literal("⚠ ALERTA DE TORNADO ")
                .withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD)
                .append(Component.literal(scale.code + " — " + scale.label)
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
        this.alertBar.setProgress(isDissipating() ? Math.max(0.0F, 1.0F - this.dissipateCounter / 30.0F) : remaining);
        this.alertBar.setDarkenScreen(scale.level >= 3);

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
        double radius = scale.pullRadius * strength;
        double maxHeight = scale.height * 0.88;

        AABB area = new AABB(
                this.getX() - radius, this.getY() - 4.0, this.getZ() - radius,
                this.getX() + radius, this.getY() + maxHeight, this.getZ() + radius
        );

        List<Entity> targets = this.level().getEntities(this, area, entity -> {
            if (entity instanceof TornadoEntity || entity instanceof DebrisBlockEntity) return false;
            if (entity instanceof Player player) {
                if (player.isSpectator()) return false;
                if (player.isCreative() && player.getAbilities().flying) return false;
            }
            return entity.isAlive();
        });

        for (Entity target : targets) {
            double relX = target.getX() - this.getX();
            double relZ = target.getZ() - this.getZ();
            double relY = target.getY() - this.getY();
            double horizDist = Math.hypot(relX, relZ);

            if (horizDist > radius || horizDist < 0.05) {
                continue;
            }

            float heightRatio = Mth.clamp((float) (relY / maxHeight), 0.0F, 1.0F);
            float coreRadius = getFunnelRadiusAt(heightRatio) * 0.85F;

            // Smooth falloff from funnel edge to outer pullRadius
            double proximity = 1.0 - (horizDist / radius);
            double factor = proximity * proximity * strength;

            // Lighter entities (items) get swept more easily
            double massMult = (target instanceof ItemEntity) ? 1.45 : (target instanceof LivingEntity ? 1.0 : 1.15);

            double nx = relX / horizDist;
            double nz = relZ / horizDist;

            // Tangent vector (counter-clockwise swirl)
            double tx = -nz;
            double tz = nx;

            // Pull inward if outside core, gently push outward if deep inside eye so entities orbit around funnel
            double radialDir = horizDist > coreRadius ? -1.0 : 0.45;
            double radialForce = scale.pullStrength * factor * massMult * radialDir;
            double swirlForce = scale.swirlStrength * factor * massMult;

            // Strong vertical lift near the funnel wall, tapering near top so players aren't shot into space
            double liftFactor = Math.max(0.0, 1.0 - Math.abs(horizDist - coreRadius) / Math.max(4.0, radius * 0.65));
            double ceilingDamp = relY > maxHeight * 0.72 ? -0.04 : 1.0;
            double liftForce = scale.liftStrength * liftFactor * strength * massMult * ceilingDamp;

            Vec3 current = target.getDeltaMovement();
            double vx = Mth.clamp(current.x + nx * radialForce + tx * swirlForce, -1.75, 1.75);
            double vy = Mth.clamp(current.y + liftForce, -1.2, 1.15);
            double vz = Mth.clamp(current.z + nz * radialForce + tz * swirlForce, -1.75, 1.75);

            target.setDeltaMovement(vx, vy, vz);
            target.hurtMarked = true;

            // Reduce fatal instant fall damage slightly on EF0/EF1 while allowing thrilling throws on EF2-EF5
            if (scale.level <= 1 && target.fallDistance > 4.0F) {
                target.fallDistance = 4.0F;
            }
        }
    }

    private void ripBlocksAndSpawnDebris(float strength) {
        TornadoScale scale = getScale();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();

        // Throttle block checks slightly on LOW quality for Helio G99 max FPS
        if (quality == TornadoPerformance.Quality.LOW && (this.tickCount % 2 != 0)) {
            return;
        }

        int maxDebris = Math.min(scale.idealDebrisCount, quality.maxDebrisPerTornado);
        int activeDebris = countNearbyDebris(scale.topRadius + 14.0);

        int attempts = Math.max(1, scale.blocksPerTick);
        double ripRadius = Math.max(2.0, scale.baseRadius * 1.45 * strength);

        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < attempts; i++) {
            double angle = this.random.nextDouble() * Mth.TWO_PI;
            double dist = Math.sqrt(this.random.nextDouble()) * ripRadius;
            int bx = Mth.floor(this.getX() + Math.cos(angle) * dist);
            int bz = Mth.floor(this.getZ() + Math.sin(angle) * dist);

            int topY = this.level().getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz) - 1;
            int minY = Mth.floor(this.getY()) - 1;
            int maxY = Math.min(topY, Mth.floor(this.getY()) + 10 + scale.level * 3);
            if (maxY < minY) {
                continue;
            }

            // Pick a block from upper exposed layers first
            int by = maxY - this.random.nextInt(Math.min(5, Math.max(1, maxY - minY + 1)));
            mutablePos.set(bx, by, bz);

            if (!this.level().isLoaded(mutablePos)) {
                continue;
            }

            BlockState state = this.level().getBlockState(mutablePos);
            if (!canRipBlock(state, mutablePos, scale)) {
                continue;
            }

            // Remove block cleanly without dropping hundreds of laggy item entities
            this.level().setBlock(mutablePos, Blocks.AIR.defaultBlockState(), 3);

            // Turn a portion of ripped blocks into lightweight swirling 3D debris
            if (activeDebris < maxDebris && this.random.nextFloat() < 0.42F) {
                DebrisBlockEntity debris = DebrisBlockEntity.create(
                        this.level(), this, state,
                        bx + 0.5, by + 0.5, bz + 0.5,
                        (float) Math.max(1.2, dist)
                );
                this.level().addFreshEntity(debris);
                activeDebris++;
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
        // Avoid breaking chests/containers with tile entities so players don't lose inventories silently unless EF5
        if (state.hasBlockEntity() && scale.level < 5) {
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
                // Visual-only prevents wild fire spread that kills FPS on mobile GPUs
                bolt.setVisualOnly(true);
                serverLevel.addFreshEntity(bolt);
                this.entityData.set(FLASH_TICKS, 6);
            }
        }
    }

    private void clientTick() {
        float strength = getVisualStrength(0.0F);
        if (strength <= 0.08F) return;

        TornadoScale scale = getScale();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();

        // 1. Swirling ground dust particles matching the exact block under the tornado!
        BlockPos groundPos = BlockPos.containing(this.getX(), this.getY() - 0.5, this.getZ());
        BlockState groundState = this.level().getBlockState(groundPos);
        if (groundState.isAir()) {
            groundState = Blocks.DIRT.defaultBlockState();
        }

        int dustCount = quality.particleMultiplier + (scale.level >= 3 ? 1 : 0);
        for (int i = 0; i < dustCount; i++) {
            double angle = this.random.nextDouble() * Mth.TWO_PI;
            double r = scale.baseRadius * (0.65 + this.random.nextDouble() * 1.15) * strength;
            double px = this.getX() + Math.cos(angle) * r;
            double py = this.getY() + 0.3 + this.random.nextDouble() * (2.5 + scale.level * 0.8);
            double pz = this.getZ() + Math.sin(angle) * r;

            double swirlSpeed = 0.22 + scale.level * 0.08;
            double vx = -Math.sin(angle) * swirlSpeed;
            double vz = Math.cos(angle) * swirlSpeed;
            double vy = 0.14 + this.random.nextDouble() * 0.18;

            this.level().addParticle(new BlockParticleOption(ParticleTypes.BLOCK, groundState), px, py, pz, vx, vy, vz);
        }

        // 2. Soft mist / cloud puffs ascending around the funnel (lightweight, great depth!)
        if (this.tickCount % (quality == TornadoPerformance.Quality.LOW ? 3 : 2) == 0) {
            int cloudPuffs = Math.max(1, quality.particleMultiplier / 2);
            for (int i = 0; i < cloudPuffs; i++) {
                float hNorm = this.random.nextFloat() * 0.85F;
                double angle = this.random.nextDouble() * Mth.TWO_PI;
                double r = getFunnelRadiusAt(hNorm) * (1.05 + this.random.nextDouble() * 0.35) * strength;
                double px = this.getX() + Math.cos(angle) * r;
                double py = this.getY() + hNorm * scale.height * strength;
                double pz = this.getZ() + Math.sin(angle) * r;

                double vx = -Math.sin(angle) * (0.18 + scale.level * 0.06);
                double vz = Math.cos(angle) * (0.18 + scale.level * 0.06);
                double vy = 0.08 + this.random.nextDouble() * 0.08;

                this.level().addParticle(
                        scale.level >= 3 ? ParticleTypes.LARGE_SMOKE : ParticleTypes.CAMPFIRE_COSY_SMOKE,
                        px, py, pz, vx * 0.55, vy * 0.6, vz * 0.55
                );
            }
        }

        // 3. Atmospheric roaring wind & rumble sound (client-local, gentle interval)
        if (this.tickCount % 18 == 0) {
            float vol = (0.75F + scale.level * 0.35F) * strength;
            this.level().playLocalSound(
                    this.getX(), this.getY() + 6.0, this.getZ(),
                    SoundEvents.WEATHER_RAIN_ABOVE, SoundSource.WEATHER,
                    vol, scale.soundPitch * 0.65F, false
            );
            if (scale.level >= 2 && this.tickCount % 36 == 0) {
                this.level().playLocalSound(
                        this.getX(), this.getY() + 10.0, this.getZ(),
                        SoundEvents.ENDER_DRAGON_FLAP, SoundSource.WEATHER,
                        vol * 0.45F, 0.48F, false
                );
            }
        }
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains("Scale")) {
            setScale(TornadoScale.byLevel(tag.getInt("Scale")));
        }
        if (tag.contains("MaxLifetime")) {
            setMaxLifetime(tag.getInt("MaxLifetime"));
        }
        if (tag.contains("AgeTicks")) {
            this.entityData.set(AGE_TICKS, tag.getInt("AgeTicks"));
        }
        setStationary(tag.getBoolean("Stationary"));
        this.moveAngle = tag.getFloat("MoveAngle");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("Scale", getScale().level);
        tag.putInt("MaxLifetime", getMaxLifetime());
        tag.putInt("AgeTicks", getAgeTicks());
        tag.putBoolean("Stationary", isStationary());
        tag.putFloat("MoveAngle", this.moveAngle);
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        return NetworkHooks.getEntitySpawningPacket(this);
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        TornadoScale s = getScale();
        double r = Math.max(s.wallCloudRadius, s.topRadius) + 12.0;
        return new AABB(
                this.getX() - r, this.getY() - 8.0, this.getZ() - r,
                this.getX() + r, this.getY() + s.height + 24.0, this.getZ() + r
        );
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < 256.0 * 256.0;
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
