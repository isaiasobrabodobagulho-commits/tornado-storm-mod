package com.tornadostorm.client;

import com.mojang.blaze3d.systems.RenderSystem;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Tornado Storm v3.1 Sky & Long-Range Supercell Renderer (ProtoManly-inspired for mobile!):
 * - Temporarily extends RenderSystem fog during cloud & distant tornado rendering so low mobile
 *   Render Distance NEVER hides tornadoes or clouds!
 * - Uses ModRenderTypes.volumetricCloud (depth-write OFF) + back-to-front sorting so fluffy
 *   clouds look thick, cottony, and massive with zero hard cuts.
 * - Uses sky-projection scaling for very distant tornadoes (up to 580 blocks) so even 4-6 chunk
 *   render distance without Distant Horizons shows the funnel and massive supercell on the horizon!
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoSkyRenderer {

    private static final ResourceLocation CLOUD_PUFF_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/cloud_puff.png");
    private static final ResourceLocation SKY_BLANK_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/sky_blank.png");

    private static final double MAX_LONG_RANGE_DIST = 580.0;

    private record CloudPuff(
            float x, float y, float z,
            float halfW, float halfH,
            float r, float g, float b, float a,
            double distSq
    ) {}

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

        // === STAGE 1: Storm Sky Gradient Overcast + Dense Ambient Fluffy Sky Clouds ===
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            float stormIntensity = TornadoAtmosphereEvents.getStormIntensity();
            float flashIntensity = TornadoAtmosphereEvents.getFlashIntensity();
            int dominantScale = TornadoAtmosphereEvents.getDominantScale();

            float prevFogStart = RenderSystem.getShaderFogStart();
            float prevFogEnd = RenderSystem.getShaderFogEnd();
            // Push fog far away so sky dome and clouds are ALWAYS crisp and visible on low render distance!
            RenderSystem.setShaderFogStart(900.0F);
            RenderSystem.setShaderFogEnd(1800.0F);

            if (TornadoPerformance.isEffectsEnabled() && (stormIntensity > 0.01F || flashIntensity > 0.01F)) {
                renderStormSkyOvercast(poseStack, bufferSource, stormIntensity, flashIntensity, dominantScale);
            }

            if (TornadoPerformance.isCustomCloudsEnabled()) {
                renderAmbientSkyClouds(poseStack, bufferSource, camera, level, gameTime, stormIntensity, flashIntensity, dominantScale);
            }

            bufferSource.endBatch();
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
            return;
        }

        // === STAGE 2: Massive Fluffy Supercells + Long-Range Funnels (Visible up to 580 blocks!) ===
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            Collection<ClientTornadoTracker.TrackedTornado> trackedList = ClientTornadoTracker.getActiveTornadoes();
            if (trackedList.isEmpty()) {
                return;
            }

            Vec3 camPos = camera.getPosition();
            Vector3f camLeft = camera.getLeftVector();
            Vector3f camUp = camera.getUpVector();
            float rx = -camLeft.x(), ry = -camLeft.y(), rz = -camLeft.z();
            float ux = camUp.x(), uy = camUp.y(), uz = camUp.z();

            // Far clip distance of Minecraft's projection matrix
            float farClip = Math.max(220.0F, mc.gameRenderer.getDepthFar());
            float maxProjectDist = farClip * 0.72F;

            // Save fog & expand it dramatically so neither distant funnels nor massive supercells vanish in mobile fog!
            float prevFogStart = RenderSystem.getShaderFogStart();
            float prevFogEnd = RenderSystem.getShaderFogEnd();
            RenderSystem.setShaderFogStart(480.0F);
            RenderSystem.setShaderFogEnd(1100.0F);

            long now = System.currentTimeMillis();
            List<CloudPuff> allSupercellPuffs = new ArrayList<>(128);

            for (ClientTornadoTracker.TrackedTornado tracked : trackedList) {
                float lerpFrac = Mth.clamp((now - tracked.lastUpdateMillis) / 250.0F, 0.0F, 1.0F);
                double tx = tracked.getInterpX(lerpFrac);
                double ty = tracked.getInterpY(lerpFrac);
                double tz = tracked.getInterpZ(lerpFrac);

                Entity localEntity = level.getEntity(tracked.entityId);
                boolean locallyRendered = false;
                if (localEntity instanceof TornadoEntity te && te.isAlive()) {
                    tx = Mth.lerp(partialTick, te.xOld, te.getX());
                    ty = Mth.lerp(partialTick, te.yOld, te.getY());
                    tz = Mth.lerp(partialTick, te.zOld, te.getZ());
                    double localDist = Math.hypot(tx - camPos.x, tz - camPos.z);
                    // Only skip distant funnel if local entity renderer is genuinely within active fog/view range
                    double safeLocalRange = Math.max(48.0, Math.min(prevFogEnd * 0.78, mc.options.getEffectiveRenderDistance() * 11.0));
                    locallyRendered = localDist < safeLocalRange;
                }

                double relX = tx - camPos.x;
                double relY = ty - camPos.y;
                double relZ = tz - camPos.z;
                double dist3D = Math.sqrt(relX * relX + relY * relY + relZ * relZ);

                if (dist3D > MAX_LONG_RANGE_DIST || tracked.visualStrength <= 0.02F) {
                    continue;
                }

                float distFade = dist3D > 470.0
                        ? Mth.clamp((float) ((MAX_LONG_RANGE_DIST - dist3D) / 110.0), 0.0F, 1.0F)
                        : 1.0F;

                // Horizon projection compression: if tornado is farther than mobile farClip, scale position
                // & size proportionally along the exact same sightline so it NEVER clips out of view!
                float projScale = 1.0F;
                double drawX = relX;
                double drawY = relY;
                double drawZ = relZ;
                if (dist3D > maxProjectDist) {
                    projScale = (float) (maxProjectDist / dist3D);
                    drawX *= projScale;
                    drawY *= projScale;
                    drawZ *= projScale;
                }

                TornadoScale scale = tracked.getScale();
                float strength = tracked.visualStrength * distFade;
                float flashBoost = tracked.flashTicks > 0 ? (tracked.flashTicks / 6.0F) : 0.0F;

                // 1. Render distant funnel if outside close entity range
                if (!locallyRendered) {
                    poseStack.pushPose();
                    poseStack.translate(drawX, drawY, drawZ);
                    if (projScale < 0.999F) {
                        poseStack.scale(projScale, projScale, projScale);
                    }
                    TornadoRenderer.renderDistantFunnel(
                            poseStack, bufferSource, scale,
                            tracked.ageTicks + partialTick, gameTime,
                            strength, flashBoost, LightTexture.FULL_BRIGHT
                    );
                    poseStack.popPose();
                }

                // 2. Collect massive fluffy supercell clouds (wall cloud + huge shelf cloud + towering anvil)
                collectSupercellPuffs(
                        allSupercellPuffs, scale,
                        (float) drawX, (float) drawY, (float) drawZ, projScale,
                        gameTime, strength, flashBoost
                );
            }

            // Sort all supercell cloud puffs strictly back-to-front for lush volumetric blending!
            if (!allSupercellPuffs.isEmpty()) {
                allSupercellPuffs.sort(Comparator.comparingDouble(CloudPuff::distSq).reversed());
                VertexConsumer cloudConsumer = bufferSource.getBuffer(ModRenderTypes.volumetricCloud(CLOUD_PUFF_TEX));
                poseStack.pushPose();
                PoseStack.Pose pose = poseStack.last();
                Matrix4f mat = pose.pose();
                Matrix3f normalMat = pose.normal();

                for (CloudPuff p : allSupercellPuffs) {
                    drawBillboardQuad(
                            cloudConsumer, mat, normalMat,
                            p.x, p.y, p.z, p.halfW, p.halfH,
                            rx, ry, rz, ux, uy, uz,
                            p.r, p.g, p.b, p.a, LightTexture.FULL_BRIGHT
                    );
                }
                poseStack.popPose();
            }

            bufferSource.endBatch();
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
        }
    }

    /**
     * ProtoManly-inspired storm sky gradient:
     * Keeps a moody luminous greenish-teal glow near the horizon (so the dark funnel silhouette POPS!)
     * while turning the upper sky dome deeply brooding and dark overhead.
     */
    private static void renderStormSkyOvercast(PoseStack poseStack, MultiBufferSource bufferSource,
                                               float stormIntensity, float flashIntensity, int dominantScale) {
        VertexConsumer consumer = bufferSource.getBuffer(ModRenderTypes.volumetricCloud(SKY_BLANK_TEX));
        poseStack.pushPose();

        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        // Upper dome: dark stormy charcoal-slate; Horizon band: classic greenish-teal storm glow for crisp funnel contrast!
        float darkScale = 0.42F + dominantScale * 0.10F;
        float maxAlpha = Mth.clamp(stormIntensity * darkScale * 0.88F, 0.0F, 0.84F);

        float topR = dominantScale >= 4 ? 0.09F : (dominantScale >= 2 ? 0.14F : 0.24F);
        float topG = dominantScale >= 4 ? 0.12F : (dominantScale >= 2 ? 0.18F : 0.28F);
        float topB = dominantScale >= 4 ? 0.16F : (dominantScale >= 2 ? 0.23F : 0.34F);

        float horR = dominantScale >= 3 ? 0.24F : 0.36F;
        float horG = dominantScale >= 3 ? 0.34F : 0.42F;
        float horB = dominantScale >= 3 ? 0.36F : 0.48F;

        if (flashIntensity > 0.01F) {
            float fl = Mth.clamp(flashIntensity * 0.52F, 0.0F, 0.62F);
            topR = Mth.lerp(fl, topR, 0.72F);
            topG = Mth.lerp(fl, topG, 0.82F);
            topB = Mth.lerp(fl, topB, 0.98F);
            horR = Mth.lerp(fl, horR, 0.80F);
            horG = Mth.lerp(fl, horG, 0.88F);
            horB = Mth.lerp(fl, horB, 1.00F);
        }

        float radius = 64.0F;
        int slices = 16;
        int stacks = 6;
        for (int st = 0; st < stacks; st++) {
            float t0 = st / (float) stacks;
            float t1 = (st + 1) / (float) stacks;
            float phi0 = -0.10F + t0 * (Mth.HALF_PI + 0.10F);
            float phi1 = -0.10F + t1 * (Mth.HALF_PI + 0.10F);

            float y0 = Mth.sin(phi0) * radius;
            float r0 = Mth.cos(phi0) * radius;
            float y1 = Mth.sin(phi1) * radius;
            float r1 = Mth.cos(phi1) * radius;

            // Smooth vertical gradient: brighter horizon -> darker brooding zenith
            float rCol0 = Mth.lerp(t0, horR, topR);
            float gCol0 = Mth.lerp(t0, horG, topG);
            float bCol0 = Mth.lerp(t0, horB, topB);
            float a0 = maxAlpha * Mth.lerp(t0, 0.42F, 1.0F);

            float rCol1 = Mth.lerp(t1, horR, topR);
            float gCol1 = Mth.lerp(t1, horG, topG);
            float bCol1 = Mth.lerp(t1, horB, topB);
            float a1 = maxAlpha * Mth.lerp(t1, 0.42F, 1.0F);

            for (int sl = 0; sl < slices; sl++) {
                float th0 = (sl / (float) slices) * Mth.TWO_PI;
                float th1 = ((sl + 1) / (float) slices) * Mth.TWO_PI;
                float c0 = Mth.cos(th0), s0 = Mth.sin(th0);
                float c1 = Mth.cos(th1), s1 = Mth.sin(th1);

                addVertex(consumer, mat, normalMat, c0 * r0, y0, s0 * r0, rCol0, gCol0, bCol0, a0, 0, 0, 0, -1, 0, LightTexture.FULL_BRIGHT);
                addVertex(consumer, mat, normalMat, c1 * r0, y0, s1 * r0, rCol0, gCol0, bCol0, a0, 1, 0, 0, -1, 0, LightTexture.FULL_BRIGHT);
                addVertex(consumer, mat, normalMat, c1 * r1, y1, s1 * r1, rCol1, gCol1, bCol1, a1, 1, 1, 0, -1, 0, LightTexture.FULL_BRIGHT);
                addVertex(consumer, mat, normalMat, c0 * r1, y1, s0 * r1, rCol1, gCol1, bCol1, a1, 0, 1, 0, -1, 0, LightTexture.FULL_BRIGHT);
            }
        }

        poseStack.popPose();
    }

    /**
     * Dense, clearly visible fluffy volumetric sky clouds drifting overhead (replaces flat vanilla clouds).
     */
    private static void renderAmbientSkyClouds(PoseStack poseStack, MultiBufferSource bufferSource,
                                               Camera camera, ClientLevel level, float gameTime,
                                               float stormIntensity, float flashIntensity, int dominantScale) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int cloudCount = switch (quality) {
            case LOW -> 32;
            case MEDIUM -> 54;
            case HIGH -> 80;
        };

        Vec3 camPos = camera.getPosition();
        Vector3f camLeft = camera.getLeftVector();
        Vector3f camUp = camera.getUpVector();
        float rx = -camLeft.x(), ry = -camLeft.y(), rz = -camLeft.z();
        float ux = camUp.x(), uy = camUp.y(), uz = camUp.z();

        float dayBrightness = Mth.clamp(level.getSkyDarken() < 6 ? 1.0F - level.getSkyDarken() * 0.11F : 0.34F, 0.25F, 1.0F);
        float stormDark = 1.0F - stormIntensity * (0.42F + dominantScale * 0.06F);

        float baseR = Mth.clamp(dayBrightness * stormDark * 0.96F + flashIntensity * 0.42F, 0.16F, 1.0F);
        float baseG = Mth.clamp(dayBrightness * stormDark * 0.98F + flashIntensity * 0.46F, 0.18F, 1.0F);
        float baseB = Mth.clamp(dayBrightness * stormDark * 1.03F + flashIntensity * 0.56F, 0.22F, 1.0F);

        float driftSpeed = 0.07F + stormIntensity * (0.16F + dominantScale * 0.09F);
        float cellSpan = 360.0F;
        float cloudBaseY = Math.max((float) camPos.y + 46.0F, 132.0F);

        List<CloudPuff> skyPuffs = new ArrayList<>(cloudCount);

        for (int i = 0; i < cloudCount; i++) {
            float seedA = frac(Math.sin(i * 12.9898F + 78.233F) * 43758.5453F);
            float seedB = frac(Math.sin(i * 39.3468F + 11.135F) * 24634.6345F);
            float seedC = frac(Math.sin(i * 73.1560F + 52.235F) * 61534.1234F);

            double worldX = seedA * cellSpan + gameTime * driftSpeed;
            double worldZ = seedB * cellSpan + gameTime * driftSpeed * 0.35F;

            float relX = (float) wrap(worldX - camPos.x, cellSpan);
            float relZ = (float) wrap(worldZ - camPos.z, cellSpan);
            double horizDist = Math.hypot(relX, relZ);

            float edgeFade = Mth.clamp((float) ((cellSpan * 0.48 - horizDist) / 50.0), 0.0F, 1.0F);
            if (edgeFade <= 0.02F) continue;

            float relY = (cloudBaseY + (seedC - 0.5F) * 20.0F) - (float) camPos.y;
            float sizeW = (34.0F + seedC * 36.0F) * (1.0F + stormIntensity * 0.38F);
            float sizeH = sizeW * 0.48F;

            float shade = 0.86F + seedC * 0.16F;
            // High visibility alpha so clouds are bold and unmistakable!
            float alpha = Mth.clamp((0.84F + stormIntensity * 0.14F) * edgeFade, 0.0F, 0.96F);
            double distSq = relX * relX + relY * relY + relZ * relZ;

            skyPuffs.add(new CloudPuff(
                    relX, relY, relZ, sizeW, sizeH,
                    baseR * shade, baseG * shade, baseB * shade, alpha, distSq
            ));
        }

        skyPuffs.sort(Comparator.comparingDouble(CloudPuff::distSq).reversed());
        VertexConsumer consumer = bufferSource.getBuffer(ModRenderTypes.volumetricCloud(CLOUD_PUFF_TEX));
        poseStack.pushPose();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        for (CloudPuff p : skyPuffs) {
            drawBillboardQuad(
                    consumer, mat, normalMat,
                    p.x, p.y, p.z, p.halfW, p.halfH,
                    rx, ry, rz, ux, uy, uz,
                    p.r, p.g, p.b, p.a, LightTexture.FULL_BRIGHT
            );
        }
        poseStack.popPose();
    }

    /**
     * Generates a MASSIVE, dense, multi-tiered ProtoManly-inspired supercell storm cloud formation:
     * - EF0: ~34m wide light storm cloud base
     * - EF3: ~105m wide dark shelf cloud + rotating wall cloud
     * - EF5: ~185m radius (370 blocks across!) colossal towering supercell covering the sky!
     */
    private static void collectSupercellPuffs(List<CloudPuff> out, TornadoScale scale,
                                              float centerX, float centerY, float centerZ, float projScale,
                                              float gameTime, float strength, float flashBoost) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        float qualityMult = switch (quality) {
            case LOW -> 0.62F;
            case MEDIUM -> 0.85F;
            case HIGH -> 1.00F;
        };

        // Massive supercell radius scaling dramatically from EF0 to EF5!
        float[] supercellRadii = {34.0F, 52.0F, 76.0F, 108.0F, 145.0F, 185.0F};
        float spreadRadius = supercellRadii[scale.level] * (0.45F + 0.55F * strength) * projScale;

        int totalPuffs = Math.max(18, Math.round((28 + scale.level * 16) * qualityMult));
        float rotSpeed = 0.012F + scale.level * scale.level * 0.0052F;
        float topY = scale.height * projScale;

        // Contrast-rich storm palette: dark brooding core belly + lighter outer silver-gray cloud edges!
        float darkCore = Mth.clamp(0.84F - scale.level * 0.105F, 0.28F, 0.86F);
        float baseR = Mth.clamp(darkCore * 0.90F + flashBoost * 0.48F, 0.14F, 1.0F);
        float baseG = Mth.clamp(darkCore * 0.94F + flashBoost * 0.52F, 0.16F, 1.0F);
        float baseB = Mth.clamp(darkCore * 1.04F + flashBoost * 0.66F, 0.20F, 1.0F);

        final float goldenAngle = 2.3999632F;

        for (int i = 0; i < totalPuffs; i++) {
            float frac = (float) i / (float) totalPuffs; // 0 = inner wall cloud, 1 = vast outer shelf/anvil
            float seedA = frac(Math.sin(i * 19.19F + 3.7F) * 14375.54F);
            float seedB = frac(Math.sin(i * 47.73F + 9.2F) * 28419.21F);

            float localSpin = gameTime * rotSpeed * (1.75F - frac * 0.95F);
            float angle = i * goldenAngle + localSpin;
            float dist = Mth.sqrt(frac) * spreadRadius * (0.86F + seedA * 0.26F);

            float px = centerX + Mth.cos(angle) * dist;
            float pz = centerZ + Mth.sin(angle) * dist;

            // 3 dramatic cloud tiers:
            // Tier 1 (0..0.24): Lowered dark Wall Cloud collar wrapping the funnel top
            // Tier 2 (0.24..0.72): Vast overhanging Shelf Cloud / Mesocyclone deck
            // Tier 3 (0.72..1.0): Towering Cumulonimbus Anvil billowing high above
            float localY;
            float sizeMult;
            float shade;
            if (frac < 0.24F) {
                localY = (-5.5F + frac * 18.0F + (seedB - 0.5F) * 4.0F) * projScale;
                sizeMult = 0.78F;
                shade = 0.62F + frac * 0.50F; // Brooding dark wall cloud collar
            } else if (frac < 0.72F) {
                localY = (2.0F + (frac - 0.24F) * 22.0F + (seedB - 0.5F) * 6.0F) * projScale;
                sizeMult = 1.18F;
                shade = 0.76F + (frac - 0.24F) * 0.55F; // Dark underside fading to bright storm edge
            } else {
                localY = (14.0F + (frac - 0.72F) * 32.0F + (seedB - 0.5F) * 9.0F) * projScale;
                sizeMult = 1.48F;
                shade = 0.95F + (frac - 0.72F) * 0.45F; // Brighter sunlit cumulonimbus top/anvil!
            }

            float py = centerY + topY + localY;
            float puffW = (18.0F + scale.level * 7.8F) * sizeMult * (0.82F + seedA * 0.36F) * (0.5F + 0.5F * strength) * projScale;
            float puffH = puffW * (0.46F + seedB * 0.14F);

            float coreFlash = flashBoost * (1.0F - frac * 0.65F) * 0.58F;
            float cr = Mth.clamp(baseR * shade + coreFlash * 0.75F, 0.10F, 1.0F);
            float cg = Mth.clamp(baseG * shade + coreFlash * 0.82F, 0.12F, 1.0F);
            float cb = Mth.clamp(baseB * shade + coreFlash * 1.00F, 0.15F, 1.0F);

            // Bold, high-opacity clouds so the supercell looks thick, heavy, and unmistakable!
            float alpha = Mth.clamp((0.96F - frac * 0.18F) * strength, 0.12F, 0.96F);
            double distSq = px * px + py * py + pz * pz;

            out.add(new CloudPuff(px, py, pz, puffW, puffH, cr, cg, cb, alpha, distSq));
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
