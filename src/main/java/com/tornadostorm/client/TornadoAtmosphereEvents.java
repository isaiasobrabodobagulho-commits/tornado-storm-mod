package com.tornadostorm.client;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Storm atmosphere controller:
 * - Reacts to all tracked tornadoes up to 340 blocks away
 * - Darkens sky/fog strongly proportional to EF scale (EF0 light -> EF5 ominous dark storm)
 * - Spawns directional wind gusts & flying dust/leaves/ash particles all around the player
 * - Applies smooth camera shake when close to strong tornadoes
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoAtmosphereEvents {

    private static float smoothedStormIntensity = 0.0F;
    private static float smoothedShake = 0.0F;
    private static float smoothedFlash = 0.0F;
    private static int dominantScale = 0;
    private static float shakeClock = 0.0F;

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

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientTornadoTracker.clear();
        smoothedStormIntensity = 0.0F;
        smoothedShake = 0.0F;
        smoothedFlash = 0.0F;
        dominantScale = 0;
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
            return;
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

            // Wider storm sky range so you feel the storm darkening from far away!
            double atmosphereRange = 130.0 + scale.level * 48.0;
            if (dist < atmosphereRange) {
                float prox = (float) (1.0 - dist / atmosphereRange);
                float scaleWeight = 0.34F + scale.level * 0.16F;
                float storm = Mth.clamp((float) Math.pow(prox, 0.72) * scaleWeight * strength * 1.35F, 0.0F, 1.0F);
                if (storm > targetStorm) {
                    targetStorm = storm;
                    bestScale = scale.level;
                    strongestNearby = tracked;
                    strongestDist = dist;
                }
            }

            double shakeRange = scale.pullRadius * 2.1 + 18.0;
            if (dist < shakeRange && scale.level >= 1) {
                float prox = (float) (1.0 - dist / shakeRange);
                float shake = prox * prox * (0.20F + scale.level * 0.26F) * strength;
                if (shake > targetShake) {
                    targetShake = shake;
                }
            }

            if (tracked.flashTicks > 0 && dist < atmosphereRange * 1.4) {
                float f = (tracked.flashTicks / 6.0F) * (float) (1.0 - dist / (atmosphereRange * 1.4));
                targetFlash = Math.max(targetFlash, f);
            }
        }

        smoothedStormIntensity = Mth.lerp(0.05F, smoothedStormIntensity, targetStorm);
        smoothedShake = Mth.lerp(0.14F, smoothedShake, targetShake);
        smoothedFlash = Mth.lerp(0.38F, smoothedFlash, targetFlash);
        dominantScale = bestScale;

        if (!mc.isPaused()) {
            shakeClock += 1.0F;
            if (strongestNearby != null && smoothedStormIntensity > 0.08F) {
                spawnAmbientWindAndParticles(level, player, strongestNearby, strongestDist, smoothedStormIntensity);
            }
        }
    }

    /**
     * Spawns sweeping wind streaks, dust, ash, and flying debris particles around the player
     * blowing tangentially toward the tornado — stronger EF = faster & denser wind!
     */
    private static void spawnAmbientWindAndParticles(ClientLevel level, Player player,
                                                     ClientTornadoTracker.TrackedTornado tornado,
                                                     double dist, float intensity) {
        TornadoScale scale = tornado.getScale();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();

        double dx = tornado.x - player.getX();
        double dz = tornado.z - player.getZ();
        double len = Math.max(1.0, dist);
        // Combine tangential swirl + inward suction so wind clearly curls toward the tornado!
        double nx = dx / len;
        double nz = dz / len;
        double tx = -nz;
        double tz = nx;

        double windSpeed = (0.35 + scale.level * 0.22) * (0.55 + intensity * 0.75);
        double vx = (tx * 0.72 + nx * 0.42) * windSpeed;
        double vz = (tz * 0.72 + nz * 0.42) * windSpeed;
        double vy = 0.04 + scale.level * 0.025;

        int windCount = switch (quality) {
            case LOW -> Math.max(1, (int) (intensity * (1 + scale.level * 0.5)));
            case MEDIUM -> Math.max(2, (int) (intensity * (2 + scale.level * 1.1)));
            case HIGH -> Math.max(3, (int) (intensity * (4 + scale.level * 1.6)));
        };

        BlockPos groundPos = BlockPos.containing(player.getX(), player.getY() - 1.0, player.getZ());
        BlockState groundState = level.getBlockState(groundPos);
        if (groundState.isAir()) {
            groundState = Blocks.SAND.defaultBlockState();
        }

        for (int i = 0; i < windCount; i++) {
            double px = player.getX() + (level.random.nextDouble() - 0.5) * 32.0;
            double py = player.getY() - 2.0 + level.random.nextDouble() * 14.0;
            double pz = player.getZ() + (level.random.nextDouble() - 0.5) * 32.0;

            float roll = level.random.nextFloat();
            if (roll < 0.35F) {
                // Fast wind mist/gust streaks
                level.addParticle(ParticleTypes.CLOUD, px, py, pz, vx * 1.15, vy, vz * 1.15);
            } else if (roll < 0.70F) {
                // Windblown ash/leaves specks slicing through the air
                level.addParticle(scale.level >= 3 ? ParticleTypes.ASH : ParticleTypes.WHITE_ASH, px, py, pz, vx * 1.35, vy * 0.8, vz * 1.35);
            } else {
                // Local terrain dust/sand/dirt kicked up by the wind!
                level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, groundState), px, py, pz, vx, vy + 0.06, vz);
            }
        }

        // Ambient howling storm wind sound near player
        if (level.getGameTime() % 24 == 0 && intensity > 0.22F) {
            float vol = Mth.clamp(intensity * (0.45F + scale.level * 0.14F), 0.15F, 1.0F);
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

        // Deeper dark storm fog scaling from cool gray (EF0-1) to ominous near-black storm slate (EF4-5)
        float targetR = dominantScale >= 4 ? 0.08F : (dominantScale >= 2 ? 0.14F : 0.24F);
        float targetG = dominantScale >= 4 ? 0.10F : (dominantScale >= 2 ? 0.18F : 0.28F);
        float targetB = dominantScale >= 4 ? 0.13F : (dominantScale >= 2 ? 0.22F : 0.33F);

        float blend = Mth.clamp(smoothedStormIntensity * (0.68F + dominantScale * 0.05F), 0.0F, 0.90F);
        float r = Mth.lerp(blend, event.getRed(), targetR);
        float g = Mth.lerp(blend, event.getGreen(), targetG);
        float b = Mth.lerp(blend, event.getBlue(), targetB);

        if (smoothedFlash > 0.01F) {
            float fl = Mth.clamp(smoothedFlash * 0.58F, 0.0F, 0.68F);
            r = Mth.lerp(fl, r, 0.78F);
            g = Mth.lerp(fl, g, 0.86F);
            b = Mth.lerp(fl, b, 1.00F);
        }

        event.setRed(r);
        event.setGreen(g);
        event.setBlue(b);
    }

    @SubscribeEvent
    public static void onRenderFog(ViewportEvent.RenderFog event) {
        if (!TornadoPerformance.isEffectsEnabled() || smoothedStormIntensity < 0.10F) {
            return;
        }
        if (event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) {
            return;
        }

        // Keep long-range horizon visible while adding atmospheric storm haze!
        float far = event.getFarPlaneDistance();
        float targetFar = Math.max(58.0F, far * (1.0F - smoothedStormIntensity * 0.32F));
        float targetNear = Math.min(event.getNearPlaneDistance(), targetFar * 0.25F);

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
        float amp = Mth.clamp(smoothedShake, 0.0F, 1.35F);

        float pitchOff = (Mth.sin(t * 2.7F) * 0.6F + Mth.cos(t * 5.3F) * 0.4F) * amp * 0.85F;
        float yawOff = (Mth.cos(t * 3.1F) * 0.6F + Mth.sin(t * 4.9F) * 0.4F) * amp * 0.85F;
        float rollOff = (Mth.sin(t * 2.1F) * 0.7F + Mth.cos(t * 4.3F) * 0.3F) * amp * 1.25F;

        event.setPitch(event.getPitch() + pitchOff);
        event.setYaw(event.getYaw() + yawOff);
        event.setRoll(event.getRoll() + rollOff);
    }
}
