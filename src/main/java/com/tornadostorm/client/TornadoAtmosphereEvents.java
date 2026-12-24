package com.tornadostorm.client;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Zero-FPS-cost atmospheric storm immersion for mobile (Helio G99) and PC:
 * - Dynamic ominous greenish-slate supercell storm fog color
 * - Subtle storm visibility reduction when near strong tornadoes
 * - Lightning sky flash when storm bolts strike
 * - Smooth organic camera shake scaled by distance and EF rating
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoAtmosphereEvents {

    private static float smoothedStormIntensity = 0.0F;
    private static float smoothedShake = 0.0F;
    private static float smoothedFlash = 0.0F;
    private static int dominantScale = 0;
    private static float shakeClock = 0.0F;

    private TornadoAtmosphereEvents() {}

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        Player player = mc.player;

        if (level == null || player == null || !TornadoPerformance.isEffectsEnabled()) {
            smoothedStormIntensity = Mth.lerp(0.15F, smoothedStormIntensity, 0.0F);
            smoothedShake = Mth.lerp(0.2F, smoothedShake, 0.0F);
            smoothedFlash = Mth.lerp(0.3F, smoothedFlash, 0.0F);
            return;
        }

        float targetStorm = 0.0F;
        float targetShake = 0.0F;
        float targetFlash = 0.0F;
        int bestScale = 0;

        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof TornadoEntity tornado && tornado.isAlive()) {
                float strength = tornado.getVisualStrength(0.0F);
                if (strength <= 0.05F) continue;

                TornadoScale scale = tornado.getScale();
                double dist = Math.hypot(player.getX() - tornado.getX(), player.getZ() - tornado.getZ());

                double atmosphereRange = 65.0 + scale.level * 30.0;
                if (dist < atmosphereRange) {
                    float prox = (float) (1.0 - dist / atmosphereRange);
                    float scaleWeight = 0.25F + scale.level * 0.15F;
                    float storm = Mth.clamp(prox * scaleWeight * strength * 1.25F, 0.0F, 1.0F);
                    if (storm > targetStorm) {
                        targetStorm = storm;
                        bestScale = scale.level;
                    }
                }

                double shakeRange = scale.pullRadius * 1.9 + 14.0;
                if (dist < shakeRange && scale.level >= 1) {
                    float prox = (float) (1.0 - dist / shakeRange);
                    float shake = prox * prox * (0.18F + scale.level * 0.24F) * strength;
                    if (shake > targetShake) {
                        targetShake = shake;
                    }
                }

                if (tornado.getFlashTicks() > 0 && dist < atmosphereRange * 1.3) {
                    float f = (tornado.getFlashTicks() / 6.0F) * (float) (1.0 - dist / (atmosphereRange * 1.3));
                    targetFlash = Math.max(targetFlash, f);
                }
            }
        }

        smoothedStormIntensity = Mth.lerp(0.05F, smoothedStormIntensity, targetStorm);
        smoothedShake = Mth.lerp(0.14F, smoothedShake, targetShake);
        smoothedFlash = Mth.lerp(0.38F, smoothedFlash, targetFlash);
        dominantScale = bestScale;

        if (!mc.isPaused()) {
            shakeClock += 1.0F;
        }
    }

    @SubscribeEvent
    public static void onComputeFogColor(ViewportEvent.ComputeFogColor event) {
        if (!TornadoPerformance.isEffectsEnabled() || (smoothedStormIntensity < 0.01F && smoothedFlash < 0.01F)) {
            return;
        }

        // Classic supercell storm tint: moody greenish-slate dark sky on strong tornadoes
        float targetR = dominantScale >= 3 ? 0.14F : 0.24F;
        float targetG = dominantScale >= 3 ? 0.19F : 0.28F;
        float targetB = dominantScale >= 3 ? 0.22F : 0.33F;

        float blend = Mth.clamp(smoothedStormIntensity * 0.78F, 0.0F, 0.80F);
        float r = Mth.lerp(blend, event.getRed(), targetR);
        float g = Mth.lerp(blend, event.getGreen(), targetG);
        float b = Mth.lerp(blend, event.getBlue(), targetB);

        if (smoothedFlash > 0.01F) {
            float fl = Mth.clamp(smoothedFlash * 0.55F, 0.0F, 0.65F);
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
        if (!TornadoPerformance.isEffectsEnabled() || smoothedStormIntensity < 0.08F) {
            return;
        }
        if (event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) {
            return;
        }

        // Gently pull fog closer for dramatic storm haze without blinding the player
        float far = event.getFarPlaneDistance();
        float targetFar = Math.max(38.0F, far * (1.0F - smoothedStormIntensity * 0.42F));
        float targetNear = Math.min(event.getNearPlaneDistance(), targetFar * 0.22F);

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
