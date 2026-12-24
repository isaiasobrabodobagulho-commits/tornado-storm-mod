package com.tornadostorm.client;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FogType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Storm atmosphere controller v4.1:
 * - Clears tracker & resets state on logout and dimension change (no Nether/End leakage)
 * - Drives pause-aware ClientTornadoTracker interpolation
 * - Modulates horizon fog color & distance safely (respecting FogType.NONE, Blindness/Darkness, and 4-chunk limits)
 * - Spawns subtle ground-level blowing dust & ash near active storms (zero blocky campfire smoke blobs!)
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoAtmosphereEvents {

    private static float smoothedStormIntensity = 0.0F;
    private static float smoothedShake = 0.0F;
    private static float smoothedFlash = 0.0F;
    private static int dominantScale = 0;
    private static float shakeClock = 0.0F;
    private static ResourceKey<Level> lastDimension = null;

    private TornadoAtmosphereEvents() {}

    public static float getStormIntensity() {
        return smoothedStormIntensity;
    }

    public static float getFlashIntensity() {
        return smoothedFlash;
    }

    public static int getDominantScale() {
        return dominantScale;
    }

    private static void resetState() {
        ClientTornadoTracker.clear();
        smoothedStormIntensity = 0.0F;
        smoothedShake = 0.0F;
        smoothedFlash = 0.0F;
        dominantScale = 0;
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        resetState();
        lastDimension = null;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        Player player = mc.player;

        if (level == null || player == null) {
            smoothedStormIntensity = 0.0F;
            smoothedShake = 0.0F;
            smoothedFlash = 0.0F;
            dominantScale = 0;
            lastDimension = null;
            return;
        }

        // Clear tracked tornadoes immediately on dimension switch (Overworld -> Nether/End)
        ResourceKey<Level> currentDim = level.dimension();
        if (lastDimension != null && !lastDimension.equals(currentDim)) {
            resetState();
        }
        lastDimension = currentDim;

        if (!mc.isPaused()) {
            ClientTornadoTracker.clientTick();
        }

        float targetStorm = 0.0F;
        float targetShake = 0.0F;
        float targetFlash = 0.0F;
        int bestScale = 0;
        ClientTornadoTracker.TrackedTornado strongestNearby = null;
        double strongestDist = Double.MAX_VALUE;

        for (ClientTornadoTracker.TrackedTornado tracked : ClientTornadoTracker.getActiveTornadoes()) {
            float strength = tracked.visualStrength;
            if (strength <= 0.05F) continue;

            TornadoScale scale = tracked.getScale();
            double dist = Math.hypot(player.getX() - tracked.x, player.getZ() - tracked.z);

            double atmosphereRange = 120.0 + scale.level * 48.0;
            if (dist < atmosphereRange) {
                float prox = (float) (1.0 - dist / atmosphereRange);
                float scaleWeight = 0.28F + scale.level * 0.16F;
                float storm = Mth.clamp((float) Math.pow(prox, 0.78) * scaleWeight * strength * 1.28F, 0.0F, 1.0F);
                if (storm > targetStorm) {
                    targetStorm = storm;
                    bestScale = scale.level;
                    strongestNearby = tracked;
                    strongestDist = dist;
                }
            }

            double shakeRange = scale.pullRadius * 2.0 + 16.0;
            if (dist < shakeRange && scale.level >= 1) {
                float prox = (float) (1.0 - dist / shakeRange);
                float shake = prox * prox * (0.18F + scale.level * 0.24F) * strength;
                if (shake > targetShake) {
                    targetShake = shake;
                }
            }

            if (tracked.flashTicks > 0 && dist < atmosphereRange * 1.35) {
                float f = (tracked.flashTicks / 6.0F) * (float) (1.0 - dist / (atmosphereRange * 1.35));
                targetFlash = Math.max(targetFlash, f);
            }
        }

        smoothedStormIntensity = Mth.lerp(0.05F, smoothedStormIntensity, targetStorm);
        smoothedShake = Mth.lerp(0.14F, smoothedShake, targetShake);
        smoothedFlash = Mth.lerp(0.38F, smoothedFlash, targetFlash);
        dominantScale = bestScale;

        if (!mc.isPaused()) {
            shakeClock += 1.0F;
            if (TornadoPerformance.isEffectsEnabled()
                    && strongestNearby != null
                    && smoothedStormIntensity > 0.12F
                    && strongestDist < (55.0 + strongestNearby.scaleLevel * 12.0)) {
                spawnAmbientWindAndParticles(level, player, strongestNearby, strongestDist, smoothedStormIntensity);
            }
        }
    }

    /**
     * Spawns subtle low-altitude terrain dust & fine ash sweeping toward the nearby tornado
     * (never floating campfire-smoke blobs far from the vortex!).
     */
    private static void spawnAmbientWindAndParticles(ClientLevel level, Player player,
                                                     ClientTornadoTracker.TrackedTornado tornado,
                                                     double dist, float intensity) {
        TornadoScale scale = tornado.getScale();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();

        double dx = tornado.x - player.getX();
        double dz = tornado.z - player.getZ();
        double len = Math.max(1.0, dist);
        double nx = dx / len;
        double nz = dz / len;
        double tx = -nz;
        double tz = nx;

        double windSpeed = (0.28 + scale.level * 0.16) * (0.55 + intensity * 0.65);
        double vx = (tx * 0.72 + nx * 0.44) * windSpeed;
        double vz = (tz * 0.72 + nz * 0.44) * windSpeed;
        double vy = 0.03 + scale.level * 0.018;

        int dustCount = switch (quality) {
            case LOW -> Math.max(1, (int) (intensity * (1 + scale.level * 0.4)));
            case MEDIUM -> Math.max(1, (int) (intensity * (1.5 + scale.level * 0.7)));
            case HIGH -> Math.max(2, (int) (intensity * (2.5 + scale.level * 1.0)));
        };

        BlockPos groundPos = BlockPos.containing(player.getX(), player.getY() - 0.6, player.getZ());
        BlockState groundState = level.getBlockState(groundPos);
        if (groundState.isAir()
                || !groundState.getFluidState().isEmpty()
                || groundState.getRenderShape() != RenderShape.MODEL) {
            groundState = Blocks.DIRT.defaultBlockState();
        }

        for (int i = 0; i < dustCount; i++) {
            double px = player.getX() + (level.random.nextDouble() - 0.5) * 24.0;
            // Hug low near the ground so dust looks kicked up off the terrain, not hovering in mid-air
            double py = player.getY() - 0.4 + level.random.nextDouble() * 3.2;
            double pz = player.getZ() + (level.random.nextDouble() - 0.5) * 24.0;

            if (scale.level >= 3 && level.random.nextFloat() < 0.35F) {
                level.addParticle(ParticleTypes.ASH, px, py + 1.2, pz, vx * 0.75, vy * 0.5, vz * 0.75);
            } else {
                level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, groundState), px, py, pz, vx, vy + 0.04, vz);
            }
        }

        // Single clean ambient storm wind sound near the player
        if (level.getGameTime() % 24 == 0 && intensity > 0.22F) {
            float vol = Mth.clamp(intensity * (0.42F + scale.level * 0.13F), 0.12F, 0.95F);
            level.playLocalSound(
                    player.getX(), player.getY() + 2.0, player.getZ(),
                    SoundEvents.WEATHER_RAIN_ABOVE, SoundSource.WEATHER,
                    vol, Mth.clamp(0.55F + (5 - scale.level) * 0.08F, 0.45F, 1.0F), false
            );
        }
    }

    @SubscribeEvent
    public static void onComputeFogColor(ViewportEvent.ComputeFogColor event) {
        if (!TornadoPerformance.isEffectsEnabled() || (smoothedStormIntensity < 0.01F && smoothedFlash < 0.01F)) {
            return;
        }
        if (event.getCamera().getFluidInCamera() != FogType.NONE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL) {
            return;
        }

        // Natural storm horizon tint: light silver-blue on EF0-EF1, ominous greenish-slate on EF4-EF5
        float targetR = dominantScale >= 4 ? 0.24F : (dominantScale >= 2 ? 0.32F : 0.46F);
        float targetG = dominantScale >= 4 ? 0.30F : (dominantScale >= 2 ? 0.38F : 0.52F);
        float targetB = dominantScale >= 4 ? 0.34F : (dominantScale >= 2 ? 0.43F : 0.58F);

        float scaleBlendCap = dominantScale <= 1 ? 0.36F : (dominantScale <= 3 ? 0.62F : 0.78F);
        float blend = Mth.clamp(smoothedStormIntensity * (0.42F + dominantScale * 0.075F), 0.0F, scaleBlendCap);
        float r = Mth.lerp(blend, event.getRed(), targetR);
        float g = Mth.lerp(blend, event.getGreen(), targetG);
        float b = Mth.lerp(blend, event.getBlue(), targetB);

        if (smoothedFlash > 0.01F) {
            float fl = Mth.clamp(smoothedFlash * 0.46F, 0.0F, 0.58F);
            r = Mth.lerp(fl, r, 0.76F);
            g = Mth.lerp(fl, g, 0.85F);
            b = Mth.lerp(fl, b, 1.00F);
        }

        event.setRed(r);
        event.setGreen(g);
        event.setBlue(b);
    }

    @SubscribeEvent
    public static void onRenderFog(ViewportEvent.RenderFog event) {
        if (!TornadoPerformance.isEffectsEnabled() || smoothedStormIntensity < 0.14F) {
            return;
        }
        if (event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) {
            return;
        }
        if (event.getCamera().getFluidInCamera() != FogType.NONE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL) {
            return;
        }
        if (mc.player != null && (mc.player.hasEffect(MobEffects.BLINDNESS) || mc.player.hasEffect(MobEffects.DARKNESS))) {
            return;
        }

        // Gentle atmospheric haze that NEVER pushes fog beyond loaded chunks (respects 4-chunk render distance)
        float far = event.getFarPlaneDistance();
        float minFloor = Math.min(far, 72.0F);
        float targetFar = Math.min(far, Math.max(minFloor, far * (1.0F - smoothedStormIntensity * 0.14F)));
        float targetNear = Math.min(event.getNearPlaneDistance(), targetFar * 0.34F);

        event.setNearPlaneDistance(targetNear);
        event.setFarPlaneDistance(targetFar);
        event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (!TornadoPerformance.isEffectsEnabled() || smoothedShake < 0.01F) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.isPaused()) {
            return;
        }

        float t = shakeClock + (float) event.getPartialTick();
        float amp = Mth.clamp(smoothedShake, 0.0F, 1.30F);

        float pitchOff = (Mth.sin(t * 2.7F) * 0.6F + Mth.cos(t * 5.3F) * 0.4F) * amp * 0.85F;
        float yawOff = (Mth.cos(t * 3.1F) * 0.6F + Mth.sin(t * 4.9F) * 0.4F) * amp * 0.85F;
        float rollOff = (Mth.sin(t * 2.1F) * 0.7F + Mth.cos(t * 4.3F) * 0.3F) * amp * 1.20F;

        event.setPitch(event.getPitch() + pitchOff);
        event.setYaw(event.getYaw() + yawOff);
        event.setRoll(event.getRoll() + rollOff);
    }
}
