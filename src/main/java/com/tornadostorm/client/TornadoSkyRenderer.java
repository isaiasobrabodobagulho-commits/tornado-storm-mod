package com.tornadostorm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Collection;

/**
 * Custom volumetric sky cloud system, storm sky darkening, supercell fluffy cloud formations,
 * and long-range (up to 580 blocks!) tornado rendering beyond normal entity view distance.
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoSkyRenderer {

    private static final ResourceLocation CLOUD_PUFF_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/cloud_puff.png");
    private static final ResourceLocation SKY_BLANK_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/sky_blank.png");

    private static final double MAX_LONG_RANGE_DIST = 580.0;

    private TornadoSkyRenderer() {}

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            return;
        }

        Camera camera = event.getCamera();
        PoseStack poseStack = event.getPoseStack();
        float partialTick = event.getPartialTick();
        float gameTime = level.getGameTime() + partialTick;
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();

        // STAGE 1: Darken the entire upper blue sky dome during storms + draw ambient volumetric sky clouds
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            float stormIntensity = TornadoAtmosphereEvents.getStormIntensity();
            float flashIntensity = TornadoAtmosphereEvents.getFlashIntensity();
            int dominantScale = TornadoAtmosphereEvents.getDominantScale();

            if (TornadoPerformance.isEffectsEnabled() && (stormIntensity > 0.01F || flashIntensity > 0.01F)) {
                renderStormSkyOvercast(poseStack, bufferSource, stormIntensity, flashIntensity, dominantScale);
            }

            if (TornadoPerformance.isCustomCloudsEnabled()) {
                renderAmbientSkyClouds(poseStack, bufferSource, camera, level, gameTime, stormIntensity, flashIntensity, dominantScale);
            }

            bufferSource.endBatch();
            return;
        }

        // STAGE 2: Supercell fluffy cloud clusters above EVERY tornado + distant funnel rendering up to 580 blocks!
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            Collection<ClientTornadoTracker.TrackedTornado> trackedList = ClientTornadoTracker.getActiveTornadoes();
            if (trackedList.isEmpty()) {
                return;
            }

            Vec3 camPos = camera.getPosition();
            Vector3f camLeft = camera.getLeftVector();
            Vector3f camUp = camera.getUpVector();

            // Right vector = -left
            float rx = -camLeft.x();
            float ry = -camLeft.y();
            float rz = -camLeft.z();
            float ux = camUp.x();
            float uy = camUp.y();
            float uz = camUp.z();

            long now = System.currentTimeMillis();

            for (ClientTornadoTracker.TrackedTornado tracked : trackedList) {
                float lerpFrac = Mth.clamp((now - tracked.lastUpdateMillis) / 250.0F, 0.0F, 1.0F);
                double tx = tracked.getInterpX(lerpFrac);
                double ty = tracked.getInterpY(lerpFrac);
                double tz = tracked.getInterpZ(lerpFrac);

                // If entity is loaded locally right now, snap to its exact interpolated position
                Entity localEntity = level.getEntity(tracked.entityId);
                boolean locallyRendered = false;
                if (localEntity instanceof TornadoEntity te && te.isAlive()) {
                    tx = Mth.lerp(partialTick, te.xOld, te.getX());
                    ty = Mth.lerp(partialTick, te.yOld, te.getY());
                    tz = Mth.lerp(partialTick, te.zOld, te.getZ());
                    double localDist = Math.hypot(tx - camPos.x, tz - camPos.z);
                    double entityRenderRange = Math.max(88.0, mc.options.getEffectiveRenderDistance() * 14.0);
                    locallyRendered = localDist < entityRenderRange;
                }

                double dist = Math.hypot(tx - camPos.x, tz - camPos.z);
                if (dist > MAX_LONG_RANGE_DIST || tracked.visualStrength <= 0.02F) {
                    continue;
                }

                // Distance fade only in the very far 480..580m zone
                float distFade = dist > 480.0
                        ? Mth.clamp((float) ((MAX_LONG_RANGE_DIST - dist) / 100.0), 0.0F, 1.0F)
                        : 1.0F;

                TornadoScale scale = tracked.getScale();
                float strength = tracked.visualStrength * distFade;
                float flashBoost = tracked.flashTicks > 0 ? (tracked.flashTicks / 6.0F) : 0.0F;

                // 1. If too far for normal EntityRenderer, render the funnel from afar right here!
                if (!locallyRendered) {
                    poseStack.pushPose();
                    poseStack.translate(tx - camPos.x, ty - camPos.y, tz - camPos.z);
                    TornadoRenderer.renderDistantFunnel(
                            poseStack, bufferSource, scale,
                            tracked.ageTicks + partialTick, gameTime,
                            strength, flashBoost, LightTexture.FULL_BRIGHT
                    );
                    poseStack.popPose();
                }

                // 2. Render volumetric fluffy supercell clouds above the tornado (scales in count, darkness & speed with EF0-EF5!)
                poseStack.pushPose();
                poseStack.translate(tx - camPos.x, ty - camPos.y, tz - camPos.z);
                renderSupercellCloudCluster(
                        poseStack, bufferSource, scale,
                        gameTime, strength, flashBoost,
                        rx, ry, rz, ux, uy, uz
                );
                poseStack.popPose();
            }

            bufferSource.endBatch();
        }
    }

    /**
     * Darkens the entire upper sky dome into an ominous storm overcast proportional to EF scale & proximity.
     */
    private static void renderStormSkyOvercast(PoseStack poseStack, MultiBufferSource bufferSource,
                                               float stormIntensity, float flashIntensity, int dominantScale) {
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.entityTranslucent(SKY_BLANK_TEX));
        poseStack.pushPose();

        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        // Deeper dark slate-green / near-night storm sky on EF4-EF5
        float darkScale = 0.45F + dominantScale * 0.11F;
        float alpha = Mth.clamp(stormIntensity * darkScale * 0.92F, 0.0F, 0.88F);
        float r = dominantScale >= 4 ? 0.06F : (dominantScale >= 2 ? 0.11F : 0.19F);
        float g = dominantScale >= 4 ? 0.08F : (dominantScale >= 2 ? 0.14F : 0.22F);
        float b = dominantScale >= 4 ? 0.11F : (dominantScale >= 2 ? 0.18F : 0.27F);

        if (flashIntensity > 0.01F) {
            float fl = Mth.clamp(flashIntensity * 0.55F, 0.0F, 0.65F);
            r = Mth.lerp(fl, r, 0.72F);
            g = Mth.lerp(fl, g, 0.82F);
            b = Mth.lerp(fl, b, 0.98F);
        }

        // Hemisphere dome around camera (radius 60, rendered inside AFTER_SKY behind everything in world)
        float radius = 60.0F;
        int slices = 16;
        int stacks = 6;
        for (int st = 0; st < stacks; st++) {
            float phi0 = -0.15F + (st / (float) stacks) * (Mth.HALF_PI + 0.15F);
            float phi1 = -0.15F + ((st + 1) / (float) stacks) * (Mth.HALF_PI + 0.15F);

            float y0 = Mth.sin(phi0) * radius;
            float r0 = Mth.cos(phi0) * radius;
            float y1 = Mth.sin(phi1) * radius;
            float r1 = Mth.cos(phi1) * radius;

            float a0 = alpha * (st == 0 ? 0.55F : 1.0F);
            float a1 = alpha;

            for (int sl = 0; sl < slices; sl++) {
                float th0 = (sl / (float) slices) * Mth.TWO_PI;
                float th1 = ((sl + 1) / (float) slices) * Mth.TWO_PI;

                float c0 = Mth.cos(th0), s0 = Mth.sin(th0);
                float c1 = Mth.cos(th1), s1 = Mth.sin(th1);

                // Inward-facing quad
                addVertex(consumer, mat, normalMat, c0 * r0, y0, s0 * r0, r, g, b, a0, 0.0F, 0.0F, 0, -1, 0, LightTexture.FULL_BRIGHT);
                addVertex(consumer, mat, normalMat, c1 * r0, y0, s1 * r0, r, g, b, a0, 1.0F, 0.0F, 0, -1, 0, LightTexture.FULL_BRIGHT);
                addVertex(consumer, mat, normalMat, c1 * r1, y1, s1 * r1, r, g, b, a1, 1.0F, 1.0F, 0, -1, 0, LightTexture.FULL_BRIGHT);
                addVertex(consumer, mat, normalMat, c0 * r1, y1, s0 * r1, r, g, b, a1, 0.0F, 1.0F, 0, -1, 0, LightTexture.FULL_BRIGHT);
            }
        }

        poseStack.popPose();
    }

    /**
     * Custom fluffy volumetric sky cloud layer replacing dull flat clouds,
     * dynamically darkening and accelerating when tornadoes are active.
     */
    private static void renderAmbientSkyClouds(PoseStack poseStack, MultiBufferSource bufferSource,
                                               Camera camera, ClientLevel level, float gameTime,
                                               float stormIntensity, float flashIntensity, int dominantScale) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int cloudCount = switch (quality) {
            case LOW -> 26;
            case MEDIUM -> 42;
            case HIGH -> 64;
        };

        Vec3 camPos = camera.getPosition();
        Vector3f camLeft = camera.getLeftVector();
        Vector3f camUp = camera.getUpVector();
        float rx = -camLeft.x(), ry = -camLeft.y(), rz = -camLeft.z();
        float ux = camUp.x(), uy = camUp.y(), uz = camUp.z();

        // Day/night brightness modulation
        float dayBrightness = Mth.clamp(level.getSkyDarken() < 6 ? 1.0F - level.getSkyDarken() * 0.11F : 0.32F, 0.22F, 1.0F);
        float stormDark = 1.0F - stormIntensity * (0.48F + dominantScale * 0.08F);

        float baseR = Mth.clamp(dayBrightness * stormDark * 0.96F + flashIntensity * 0.42F, 0.08F, 1.0F);
        float baseG = Mth.clamp(dayBrightness * stormDark * 0.98F + flashIntensity * 0.46F, 0.09F, 1.0F);
        float baseB = Mth.clamp(dayBrightness * stormDark * 1.02F + flashIntensity * 0.58F, 0.11F, 1.0F);

        float driftSpeed = 0.06F + stormIntensity * (0.14F + dominantScale * 0.08F);
        float cellSpan = 340.0F;
        float cloudBaseY = Math.max((float) camPos.y + 42.0F, 138.0F);

        VertexConsumer consumer = bufferSource.getBuffer(RenderType.entityTranslucent(CLOUD_PUFF_TEX));
        poseStack.pushPose();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        for (int i = 0; i < cloudCount; i++) {
            float seedA = frac(Math.sin(i * 12.9898F + 78.233F) * 43758.5453F);
            float seedB = frac(Math.sin(i * 39.3468F + 11.135F) * 24634.6345F);
            float seedC = frac(Math.sin(i * 73.1560F + 52.235F) * 61534.1234F);

            // Wrap clouds seamlessly around the camera in a huge grid
            double worldX = seedA * cellSpan + gameTime * driftSpeed;
            double worldZ = seedB * cellSpan + gameTime * driftSpeed * 0.35F;

            double relX = wrap(worldX - camPos.x, cellSpan);
            double relZ = wrap(worldZ - camPos.z, cellSpan);
            double horizDist = Math.hypot(relX, relZ);

            float edgeFade = Mth.clamp((float) ((cellSpan * 0.48 - horizDist) / 55.0), 0.0F, 1.0F);
            if (edgeFade <= 0.02F) continue;

            float relY = (cloudBaseY + (seedC - 0.5F) * 24.0F) - (float) camPos.y;
            float sizeW = (26.0F + seedC * 28.0F) * (1.0F + stormIntensity * 0.45F);
            float sizeH = sizeW * 0.56F;

            float shade = 0.84F + seedC * 0.20F;
            float alpha = (0.48F + stormIntensity * 0.36F) * edgeFade;

            drawBillboardQuad(
                    consumer, mat, normalMat,
                    (float) relX, relY, (float) relZ,
                    sizeW, sizeH,
                    rx, ry, rz, ux, uy, uz,
                    baseR * shade, baseG * shade, baseB * shade, alpha,
                    LightTexture.FULL_BRIGHT
            );
        }

        poseStack.popPose();
    }

    /**
     * Renders a rich, fluffy, multi-tiered supercell storm cloud formation directly above a tornado.
     * Cloud count, radius, darkness, and rotation speed all scale dramatically from EF0 to EF5!
     */
    private static void renderSupercellCloudCluster(PoseStack poseStack, MultiBufferSource bufferSource,
                                                    TornadoScale scale, float gameTime,
                                                    float strength, float flashBoost,
                                                    float rx, float ry, float rz,
                                                    float ux, float uy, float uz) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        float qualityMult = switch (quality) {
            case LOW -> 0.55F;
            case MEDIUM -> 0.82F;
            case HIGH -> 1.00F;
        };

        // More dangerous tornado = way more clouds, darker, wider, and spinning much faster!
        int totalPuffs = Math.max(10, Math.round((16 + scale.level * 14) * qualityMult));
        float rotSpeed = 0.014F + scale.level * scale.level * 0.0055F;
        float topY = scale.height;
        float spreadRadius = scale.wallCloudRadius * (1.15F + scale.level * 0.14F) * (0.45F + 0.55F * strength);

        // Darkness scales strongly from light gray (EF0) to ominous storm charcoal (EF5)
        float darkFactor = Mth.clamp(0.88F - scale.level * 0.125F, 0.22F, 0.90F);
        float baseR = Mth.clamp(darkFactor * 0.90F + flashBoost * 0.50F, 0.08F, 1.0F);
        float baseG = Mth.clamp(darkFactor * 0.94F + flashBoost * 0.54F, 0.09F, 1.0F);
        float baseB = Mth.clamp(darkFactor * 1.04F + flashBoost * 0.68F, 0.12F, 1.0F);

        VertexConsumer consumer = bufferSource.getBuffer(RenderType.entityTranslucent(CLOUD_PUFF_TEX));
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        // Golden-angle spiral distribution creates a natural billowing supercell mesocyclone
        final float goldenAngle = 2.3999632F;

        for (int i = 0; i < totalPuffs; i++) {
            float frac = (float) i / (float) totalPuffs; // 0 = inner wall-cloud collar, 1 = outer anvil shelf
            float seedA = frac(Math.sin(i * 19.19F + 3.7F) * 14375.54F);
            float seedB = frac(Math.sin(i * 47.73F + 9.2F) * 28419.21F);

            // Inner core spins faster than outer anvil shelf (real cyclone physics!)
            float localSpin = gameTime * rotSpeed * (1.65F - frac * 0.85F);
            float angle = i * goldenAngle + localSpin;
            float dist = Mth.sqrt(frac) * spreadRadius * (0.85F + seedA * 0.30F);

            float cx = Mth.cos(angle) * dist;
            float cz = Mth.sin(angle) * dist;

            // 3 vertical cloud tiers: lowered dark wall cloud at center -> wide mid-deck -> tall towering anvil
            float tierY;
            if (frac < 0.22F) {
                // Lowered wall cloud collar embracing the top of the funnel seamlessly
                tierY = topY - 4.0F + frac * 14.0F + (seedB - 0.5F) * 3.0F;
            } else if (frac < 0.70F) {
                // Thick mid storm deck
                tierY = topY + 1.5F + (frac - 0.22F) * 16.0F + (seedB - 0.5F) * 5.0F;
            } else {
                // Upper cumulonimbus anvil shelf spreading wide across the sky
                tierY = topY + 8.0F + (frac - 0.70F) * 18.0F + (seedB - 0.5F) * 6.0F;
            }

            float puffW = (11.5F + scale.level * 4.2F) * (0.72F + frac * 0.65F) * (0.82F + seedA * 0.36F) * (0.5F + 0.5F * strength);
            float puffH = puffW * (0.54F + seedB * 0.14F);

            // Inner underside is darker/more ominous; outer upper edge catches subtle sky light
            float shade = (0.64F + frac * 0.38F) * (0.88F + seedB * 0.20F);
            // Lightning illuminates the inner core most strongly!
            float coreFlash = flashBoost * (1.0F - frac * 0.65F) * 0.55F;

            float cr = Mth.clamp(baseR * shade + coreFlash * 0.75F, 0.05F, 1.0F);
            float cg = Mth.clamp(baseG * shade + coreFlash * 0.82F, 0.06F, 1.0F);
            float cb = Mth.clamp(baseB * shade + coreFlash * 1.00F, 0.08F, 1.0F);

            float alpha = Mth.clamp((0.86F - frac * 0.26F) * strength, 0.05F, 0.92F);

            drawBillboardQuad(
                    consumer, mat, normalMat,
                    cx, tierY, cz,
                    puffW, puffH,
                    rx, ry, rz, ux, uy, uz,
                    cr, cg, cb, alpha,
                    LightTexture.FULL_BRIGHT
            );
        }
    }

    private static void drawBillboardQuad(VertexConsumer consumer, Matrix4f mat, Matrix3f normalMat,
                                          float cx, float cy, float cz,
                                          float halfW, float halfH,
                                          float rx, float ry, float rz,
                                          float ux, float uy, float uz,
                                          float r, float g, float b, float a, int light) {
        float x0 = cx - rx * halfW - ux * halfH;
        float y0 = cy - ry * halfW - uy * halfH;
        float z0 = cz - rz * halfW - uz * halfH;

        float x1 = cx + rx * halfW - ux * halfH;
        float y1 = cy + ry * halfW - uy * halfH;
        float z1 = cz + rz * halfW - uz * halfH;

        float x2 = cx + rx * halfW + ux * halfH;
        float y2 = cy + ry * halfW + uy * halfH;
        float z2 = cz + rz * halfW + uz * halfH;

        float x3 = cx - rx * halfW + ux * halfH;
        float y3 = cy - ry * halfW + uy * halfH;
        float z3 = cz - rz * halfW + uz * halfH;

        addVertex(consumer, mat, normalMat, x0, y0, z0, r, g, b, a, 0.0F, 1.0F, 0, 1, 0, light);
        addVertex(consumer, mat, normalMat, x1, y1, z1, r, g, b, a, 1.0F, 1.0F, 0, 1, 0, light);
        addVertex(consumer, mat, normalMat, x2, y2, z2, r, g, b, a, 1.0F, 0.0F, 0, 1, 0, light);
        addVertex(consumer, mat, normalMat, x3, y3, z3, r, g, b, a, 0.0F, 0.0F, 0, 1, 0, light);
    }

    private static void addVertex(VertexConsumer consumer, Matrix4f mat, Matrix3f normalMat,
                                  float x, float y, float z,
                                  float r, float g, float b, float a,
                                  float u, float v,
                                  float nx, float ny, float nz, int light) {
        consumer.vertex(mat, x, y, z)
                .color(Mth.clamp(r, 0.0F, 1.0F), Mth.clamp(g, 0.0F, 1.0F), Mth.clamp(b, 0.0F, 1.0F), Mth.clamp(a, 0.0F, 1.0F))
                .uv(u, v)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(light)
                .normal(normalMat, nx, ny, nz)
                .endVertex();
    }

    private static float frac(double v) {
        return (float) (v - Math.floor(v));
    }

    private static double wrap(double val, double span) {
        double half = span * 0.5;
        double m = ((val + half) % span + span) % span;
        return m - half;
    }
}
