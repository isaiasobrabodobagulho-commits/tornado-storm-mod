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
 * Tornado Storm v4.0 — Mothership Supercell Sky Renderer (ProtoManly-inspired):
 * - 5-tier striated "Mothership" supercell (200-320 overlapping fluffy cloud puffs in concentric rings)
 *   with slow, majestic cyclone rotation (no fast fan-blade spin!)
 * - 3D branching intra-cloud lightning bolts flashing inside EF3-EF5 supercells
 * - 3D sweeping wind ribbons slicing around the player during storms (zero blocky white pixels)
 * - Natural multi-puff cumulus sky clouds replacing vanilla flat clouds
 * - Full long-range horizon rendering up to 580 blocks without Distant Horizons
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoSkyRenderer {

    private static final ResourceLocation CLOUD_PUFF_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/cloud_puff.png");
    private static final ResourceLocation SKY_BLANK_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/sky_blank.png");
    private static final ResourceLocation WIND_STREAK_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/wind_streak.png");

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

        // === STAGE 1: Storm Sky Gradient Dome + Multi-Puff Cumulus Sky Clouds ===
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            float stormIntensity = TornadoAtmosphereEvents.getStormIntensity();
            float flashIntensity = TornadoAtmosphereEvents.getFlashIntensity();
            int dominantScale = TornadoAtmosphereEvents.getDominantScale();

            float prevFogStart = RenderSystem.getShaderFogStart();
            float prevFogEnd = RenderSystem.getShaderFogEnd();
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

        // === STAGE 2: Mothership Supercells, 3D Cloud Lightning, Wind Ribbons & Distant Funnels ===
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

            float farClip = Math.max(220.0F, mc.gameRenderer.getDepthFar());
            float maxProjectDist = farClip * 0.72F;

            float prevFogStart = RenderSystem.getShaderFogStart();
            float prevFogEnd = RenderSystem.getShaderFogEnd();
            RenderSystem.setShaderFogStart(480.0F);
            RenderSystem.setShaderFogEnd(1200.0F);

            long now = System.currentTimeMillis();
            List<CloudPuff> allSupercellPuffs = new ArrayList<>(320);
            ClientTornadoTracker.TrackedTornado nearestStorm = null;
            double nearestDist = Double.MAX_VALUE;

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

                if (dist3D < nearestDist) {
                    nearestDist = dist3D;
                    nearestStorm = tracked;
                }

                float distFade = dist3D > 470.0
                        ? Mth.clamp((float) ((MAX_LONG_RANGE_DIST - dist3D) / 110.0), 0.0F, 1.0F)
                        : 1.0F;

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
                // Natural intra-cloud sheet lightning pulses on EF3-EF5 even between ground strikes!
                float intraPulse = computeIntraCloudPulse(scale, gameTime, tracked.entityId);
                float flashBoost = Math.max(tracked.flashTicks > 0 ? (tracked.flashTicks / 6.0F) : 0.0F, intraPulse);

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

                // 2. Collect 5-tier striated "Mothership" supercell puffs
                collectMothershipSupercell(
                        allSupercellPuffs, scale,
                        (float) drawX, (float) drawY, (float) drawZ, projScale,
                        gameTime, strength, flashBoost
                );

                // 3. Draw glowing 3D branching intra-cloud lightning arcs inside EF3-EF5 supercells!
                if (scale.level >= 3 && flashBoost > 0.25F) {
                    renderIntraCloudLightning(
                            poseStack, bufferSource, scale,
                            (float) drawX, (float) drawY, (float) drawZ, projScale,
                            gameTime, flashBoost, tracked.entityId
                    );
                }
            }

            // Draw all supercell cloud puffs strictly back-to-front for lush volumetric blending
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

            // 4. Sweeping 3D wind ribbons around the player (cinematic storm wind without blocky particles!)
            float stormIntensity = TornadoAtmosphereEvents.getStormIntensity();
            if (nearestStorm != null && stormIntensity > 0.12F && nearestDist < 170.0) {
                renderAmbientWindRibbons(
                        poseStack, bufferSource, camPos, nearestStorm,
                        gameTime, stormIntensity
                );
            }

            bufferSource.endBatch();
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
        }
    }

    /**
     * Generates periodic realistic intra-cloud sheet lightning flickers in EF3-EF5 supercells.
     */
    private static float computeIntraCloudPulse(TornadoScale scale, float gameTime, int seed) {
        if (scale.level < 3) return 0.0F;
        float period = scale.level == 5 ? 62.0F : (scale.level == 4 ? 92.0F : 135.0F);
        float phase = ((gameTime + seed * 17.3F) % period) / period;
        // Double-flicker lightning signature!
        if (phase < 0.045F) {
            return Mth.sin((phase / 0.045F) * Mth.PI) * 0.85F;
        }
        if (phase > 0.065F && phase < 0.105F) {
            return Mth.sin(((phase - 0.065F) / 0.040F) * Mth.PI) * 0.60F;
        }
        return 0.0F;
    }

    /**
     * Builds a dramatic 5-tier striated "Mothership" supercell (ProtoManly aesthetic):
     * Dense overlapping concentric rings so it looks like a colossal sculpted storm structure,
     * rotating slowly and majestically (NEVER fast fan-blades!).
     */
    private static void collectMothershipSupercell(List<CloudPuff> out, TornadoScale scale,
                                                   float centerX, float centerY, float centerZ, float projScale,
                                                   float gameTime, float strength, float flashBoost) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        float qualityMult = switch (quality) {
            case LOW -> 0.55F;
            case MEDIUM -> 0.88F;
            case HIGH -> 1.15F;
        };

        // Huge supercell radius scaling cleanly from EF0 to colossal EF5 Mothership!
        float[] supercellRadii = {38.0F, 58.0F, 88.0F, 128.0F, 172.0F, 220.0F};
        float maxRadius = supercellRadii[scale.level] * (0.45F + 0.55F * strength) * projScale;
        float topY = scale.height * projScale;

        // Slow, majestic mesocyclone rotation (realistic 25-90s per revolution, NOT a ceiling fan!)
        float baseOmega = 0.0022F + scale.level * 0.0011F;

        // Storm color palette: ominous brooding slate-blue-gray
        float darkCore = Mth.clamp(0.84F - scale.level * 0.095F, 0.30F, 0.86F);
        float baseR = Mth.clamp(darkCore * 0.88F, 0.14F, 0.95F);
        float baseG = Mth.clamp(darkCore * 0.94F, 0.16F, 0.98F);
        float baseB = Mth.clamp(darkCore * 1.05F, 0.21F, 1.00F);

        // 5 concentric sculpted storm tiers:
        // [0] Inner Wall Cloud Collar (dark, low, wraps funnel seamlessly)
        // [1] Lower Shelf Striation (wide dark underside ring)
        // [2] Mid Striated Mothership Rim (contrasting slightly brighter sculpted shelf band!)
        // [3] Outer Overhanging Shelf Deck (vast storm canopy with dark shadow groove)
        // [4] Towering Cumulonimbus Anvil Crown (brighter lit cloud towers high above!)
        int tiers = scale.level >= 2 ? 5 : (scale.level == 1 ? 4 : 3);

        float[] rMinF    = {0.06F, 0.22F, 0.44F, 0.68F, 0.18F};
        float[] rMaxF    = {0.24F, 0.46F, 0.70F, 1.00F, 0.74F};
        float[] yLow     = {-7.5F,  1.0F,  9.5F, 18.0F, 27.0F};
        float[] yHigh    = { 1.5F,  9.5F, 18.0F, 28.0F, 48.0F};
        float[] spinMult = { 2.4F,  1.45F, 0.95F, 0.55F, 0.40F};
        // Alternating dark/bright striation contrast gives the iconic Mothership stacked-ring look!
        float[] shadeLvl = { 0.56F, 0.70F, 0.96F, 0.76F, 1.18F};
        float[] sizeLvl  = { 0.88F, 1.12F, 1.28F, 1.48F, 1.55F};
        int[] baseCounts = { 22,    38,    52,    64,    46   };

        for (int tier = 0; tier < tiers; tier++) {
            int count = Math.max(12, Math.round(baseCounts[tier] * (0.58F + scale.level * 0.14F) * qualityMult));
            float tierSpin = gameTime * baseOmega * spinMult[tier];
            float yScale = (0.72F + scale.level * 0.13F) * projScale;

            for (int i = 0; i < count; i++) {
                float u = (float) i / (float) count;
                float seedA = frac(Math.sin((tier * 131 + i) * 17.13F + 3.1F) * 14375.54F);
                float seedB = frac(Math.sin((tier * 257 + i) * 41.79F + 7.9F) * 28419.21F);
                float seedC = frac(Math.sin((tier * 389 + i) * 63.41F + 1.7F) * 51234.87F);

                // Evenly packed closed ring with slight organic wobble -> ZERO fan-blade gaps!
                float jitterAng = (seedA - 0.5F) * (Mth.TWO_PI / count) * 0.95F;
                float angle = u * Mth.TWO_PI + tierSpin + jitterAng + tier * 0.45F;

                float rFrac = Mth.lerp(seedB, rMinF[tier], rMaxF[tier]);
                // Subtle organic billowing contour around the shelf rim
                float contour = 1.0F + 0.08F * Mth.sin(angle * 3.0F + tier * 1.5F) + 0.05F * Mth.cos(angle * 5.0F);
                float dist = rFrac * maxRadius * contour;

                // Gentle slow vertical billowing (cloud boiling in place)
                float billowY = Mth.sin(gameTime * 0.025F + seedC * Mth.TWO_PI) * 1.8F * projScale;
                float localY = Mth.lerp(seedC, yLow[tier], yHigh[tier]) * yScale + billowY;

                float px = centerX + Mth.cos(angle) * dist;
                float py = centerY + topY + localY;
                float pz = centerZ + Mth.sin(angle) * dist;

                // Generous overlapping puff sizes so every ring forms a solid, seamless cloud shelf!
                float puffW = (15.5F + scale.level * 6.8F) * sizeLvl[tier] * (0.84F + seedA * 0.34F) * (0.5F + 0.5F * strength) * projScale;
                float puffH = puffW * (tier == 4 ? 0.58F : 0.40F);

                // Directional sun/storm rim shading across the supercell (one side sunlit, opposite brooding dark!)
                float sideLight = 0.88F + 0.18F * (Mth.cos(angle) * 0.7F + Mth.sin(angle) * 0.7F);
                float shade = shadeLvl[tier] * sideLight * (0.90F + seedB * 0.18F);

                // Lightning illuminates inner wall cloud & lower striations from within!
                float lightningGlow = flashBoost * (tier <= 2 ? 0.65F : 0.25F) * (1.0F - rFrac * 0.55F);

                float cr = Mth.clamp(baseR * shade + lightningGlow * 0.74F, 0.09F, 1.0F);
                float cg = Mth.clamp(baseG * shade + lightningGlow * 0.84F, 0.11F, 1.0F);
                float cb = Mth.clamp(baseB * shade + lightningGlow * 1.00F, 0.15F, 1.0F);

                float alpha = Mth.clamp((tier == 3 ? 0.86F : 0.94F) * strength, 0.10F, 0.96F);
                double distSq = px * px + py * py + pz * pz;

                out.add(new CloudPuff(px, py, pz, puffW, puffH, cr, cg, cb, alpha, distSq));
            }
        }
    }

    /**
     * Draws branching glowing 3D intra-cloud lightning arcs spider-webbing across the underside
     * of EF3-EF5 supercells during electrical flashes.
     */
    private static void renderIntraCloudLightning(PoseStack poseStack, MultiBufferSource bufferSource,
                                                  TornadoScale scale,
                                                  float centerX, float centerY, float centerZ, float projScale,
                                                  float gameTime, float flashBoost, int entitySeed) {
        VertexConsumer consumer = bufferSource.getBuffer(ModRenderTypes.volumetricCloud(SKY_BLANK_TEX));
        poseStack.pushPose();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        int boltCount = scale.level >= 5 ? 3 : 2;
        int boltTick = (int) (gameTime / 4.0F);
        float topY = (scale.height - 2.0F) * projScale;
        float boltRadius = (32.0F + scale.level * 16.0F) * projScale;

        for (int b = 0; b < boltCount; b++) {
            float seed = frac(Math.sin((boltTick * 37 + b * 91 + entitySeed * 13) * 12.9898F) * 43758.54F);
            float startAng = seed * Mth.TWO_PI;
            float startR = (8.0F + seed * 14.0F) * projScale;

            float x = centerX + Mth.cos(startAng) * startR;
            float y = centerY + topY + (seed - 0.5F) * 6.0F * projScale;
            float z = centerZ + Mth.sin(startAng) * startR;

            float dirAng = startAng + (seed - 0.5F) * 1.2F;
            int segs = 6;
            float stepLen = boltRadius / segs;

            for (int s = 0; s < segs; s++) {
                float jx = (frac(Math.sin((boltTick + b * 17 + s * 43) * 19.7F) * 9182.3F) - 0.5F) * 10.0F * projScale;
                float jy = (frac(Math.sin((boltTick + b * 23 + s * 61) * 31.1F) * 7419.5F) - 0.55F) * 6.0F * projScale;
                float jz = (frac(Math.sin((boltTick + b * 29 + s * 79) * 47.3F) * 5321.9F) - 0.5F) * 10.0F * projScale;

                float nx = x + Mth.cos(dirAng) * stepLen + jx;
                float ny = y + jy;
                float nz = z + Mth.sin(dirAng) * stepLen + jz;

                float thick = (1.35F - s * 0.14F) * projScale;
                float alpha = Mth.clamp(flashBoost * (1.0F - s * 0.11F), 0.15F, 0.95F);

                // Outer cyan glow ribbon
                drawBoltSegment(consumer, mat, normalMat, x, y, z, nx, ny, nz, thick * 2.2F, 0.55F, 0.80F, 1.0F, alpha * 0.45F);
                // Bright white-blue electric core
                drawBoltSegment(consumer, mat, normalMat, x, y, z, nx, ny, nz, thick * 0.75F, 0.92F, 0.96F, 1.0F, alpha);

                x = nx;
                y = ny;
                z = nz;
            }
        }

        poseStack.popPose();
    }

    private static void drawBoltSegment(VertexConsumer consumer, Matrix4f mat, Matrix3f normalMat,
                                        float x0, float y0, float z0,
                                        float x1, float y1, float z1,
                                        float halfWidth, float r, float g, float b, float a) {
        addVertex(consumer, mat, normalMat, x0, y0 - halfWidth, z0, r, g, b, a, 0, 0, 0, 1, 0, LightTexture.FULL_BRIGHT);
        addVertex(consumer, mat, normalMat, x1, y1 - halfWidth, z1, r, g, b, a, 1, 0, 0, 1, 0, LightTexture.FULL_BRIGHT);
        addVertex(consumer, mat, normalMat, x1, y1 + halfWidth, z1, r, g, b, a, 1, 1, 0, 1, 0, LightTexture.FULL_BRIGHT);
        addVertex(consumer, mat, normalMat, x0, y0 + halfWidth, z0, r, g, b, a, 0, 1, 0, 1, 0, LightTexture.FULL_BRIGHT);
    }

    /**
     * Renders sleek, translucent 3D wind ribbons sweeping past the player in the storm's spiral flow.
     */
    private static void renderAmbientWindRibbons(PoseStack poseStack, MultiBufferSource bufferSource,
                                                 Vec3 camPos, ClientTornadoTracker.TrackedTornado tornado,
                                                 float gameTime, float stormIntensity) {
        TornadoScale scale = tornado.getScale();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int ribbonCount = switch (quality) {
            case LOW -> 14;
            case MEDIUM -> 24;
            case HIGH -> 36;
        };

        double dx = tornado.x - camPos.x;
        double dz = tornado.z - camPos.z;
        double len = Math.max(1.0, Math.hypot(dx, dz));
        float nx = (float) (dx / len);
        float nz = (float) (dz / len);
        // Tangential + slightly inward storm wind direction
        float windX = -nz * 0.80F + nx * 0.45F;
        float windZ = nx * 0.80F + nz * 0.45F;
        float wLen = Math.max(0.01F, Mth.sqrt(windX * windX + windZ * windZ));
        windX /= wLen;
        windZ /= wLen;

        float speed = (0.55F + scale.level * 0.28F) * (0.6F + stormIntensity * 0.7F);
        float boxSpan = 42.0F;

        VertexConsumer consumer = bufferSource.getBuffer(ModRenderTypes.volumetricCloud(WIND_STREAK_TEX));
        poseStack.pushPose();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float alpha = Mth.clamp(stormIntensity * (0.20F + scale.level * 0.045F), 0.05F, 0.44F);

        for (int i = 0; i < ribbonCount; i++) {
            float sA = frac(Math.sin(i * 23.14F + 4.1F) * 19381.4F);
            float sB = frac(Math.sin(i * 51.77F + 8.3F) * 31942.7F);
            float sC = frac(Math.sin(i * 79.31F + 1.9F) * 47291.2F);

            double wx = sA * boxSpan + gameTime * windX * speed;
            double wz = sB * boxSpan + gameTime * windZ * speed;
            float rx = (float) wrap(wx - camPos.x, boxSpan);
            float rz = (float) wrap(wz - camPos.z, boxSpan);
            float ry = (sC - 0.35F) * 16.0F + Mth.sin(gameTime * 0.12F + i) * 0.65F;

            float dist = Mth.sqrt(rx * rx + rz * rz);
            if (dist < 3.5F) continue;
            float edgeFade = Mth.clamp((boxSpan * 0.48F - dist) / 7.0F, 0.0F, 1.0F);
            if (edgeFade <= 0.02F) continue;

            float segLen = 3.8F + sA * 4.2F + scale.level * 0.7F;
            float halfH = 0.28F + sB * 0.32F;

            float x0 = rx - windX * segLen * 0.5F;
            float z0 = rz - windZ * segLen * 0.5F;
            float x1 = rx + windX * segLen * 0.5F;
            float z1 = rz + windZ * segLen * 0.5F;
            float yLift = 0.35F + scale.level * 0.12F;

            float a = alpha * edgeFade;
            addVertex(consumer, mat, normalMat, x0, ry - halfH, z0, 0.80F, 0.84F, 0.88F, a, 0.0F, 0.2F, 0, 1, 0, LightTexture.FULL_BRIGHT);
            addVertex(consumer, mat, normalMat, x1, ry + yLift - halfH, z1, 0.80F, 0.84F, 0.88F, a, 1.0F, 0.2F, 0, 1, 0, LightTexture.FULL_BRIGHT);
            addVertex(consumer, mat, normalMat, x1, ry + yLift + halfH, z1, 0.80F, 0.84F, 0.88F, a, 1.0F, 0.8F, 0, 1, 0, LightTexture.FULL_BRIGHT);
            addVertex(consumer, mat, normalMat, x0, ry + halfH, z0, 0.80F, 0.84F, 0.88F, a, 0.0F, 0.8F, 0, 1, 0, LightTexture.FULL_BRIGHT);
        }

        poseStack.popPose();
    }

    private static void renderStormSkyOvercast(PoseStack poseStack, MultiBufferSource bufferSource,
                                               float stormIntensity, float flashIntensity, int dominantScale) {
        VertexConsumer consumer = bufferSource.getBuffer(ModRenderTypes.volumetricCloud(SKY_BLANK_TEX));
        poseStack.pushPose();

        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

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
     * Natural multi-puff cumulus cloud clusters drifting across the sky (3-4 puffs per cloud!)
     * so normal skies look shader-grade even without a tornado nearby.
     */
    private static void renderAmbientSkyClouds(PoseStack poseStack, MultiBufferSource bufferSource,
                                               Camera camera, ClientLevel level, float gameTime,
                                               float stormIntensity, float flashIntensity, int dominantScale) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int clusterCount = switch (quality) {
            case LOW -> 16;
            case MEDIUM -> 26;
            case HIGH -> 36;
        };

        Vec3 camPos = camera.getPosition();
        Vector3f camLeft = camera.getLeftVector();
        Vector3f camUp = camera.getUpVector();
        float rx = -camLeft.x(), ry = -camLeft.y(), rz = -camLeft.z();
        float ux = camUp.x(), uy = camUp.y(), uz = camUp.z();

        float dayBrightness = Mth.clamp(level.getSkyDarken() < 6 ? 1.0F - level.getSkyDarken() * 0.11F : 0.34F, 0.25F, 1.0F);
        float stormDark = 1.0F - stormIntensity * (0.44F + dominantScale * 0.06F);

        float baseR = Mth.clamp(dayBrightness * stormDark * 0.96F + flashIntensity * 0.42F, 0.16F, 1.0F);
        float baseG = Mth.clamp(dayBrightness * stormDark * 0.98F + flashIntensity * 0.46F, 0.18F, 1.0F);
        float baseB = Mth.clamp(dayBrightness * stormDark * 1.03F + flashIntensity * 0.56F, 0.22F, 1.0F);

        float driftSpeed = 0.06F + stormIntensity * (0.14F + dominantScale * 0.07F);
        float cellSpan = 420.0F;
        float cloudBaseY = Math.max((float) camPos.y + 52.0F, 138.0F);

        List<CloudPuff> skyPuffs = new ArrayList<>(clusterCount * 4);

        // Local 4-puff cumulus cluster offsets (flat base + billowy top crown)
        float[] ox = {  0.0F, -0.58F,  0.56F,  0.08F };
        float[] oy = {  0.0F, -0.08F, -0.06F,  0.34F };
        float[] oz = {  0.0F,  0.22F, -0.24F,  0.05F };
        float[] os = {  1.00F, 0.78F,  0.80F,  0.72F };
        float[] sh = {  0.90F, 0.84F,  0.86F,  1.08F };

        for (int i = 0; i < clusterCount; i++) {
            float seedA = frac(Math.sin(i * 12.9898F + 78.233F) * 43758.5453F);
            float seedB = frac(Math.sin(i * 39.3468F + 11.135F) * 24634.6345F);
            float seedC = frac(Math.sin(i * 73.1560F + 52.235F) * 61534.1234F);

            double worldX = seedA * cellSpan + gameTime * driftSpeed;
            double worldZ = seedB * cellSpan + gameTime * driftSpeed * 0.30F;

            float centerX = (float) wrap(worldX - camPos.x, cellSpan);
            float centerZ = (float) wrap(worldZ - camPos.z, cellSpan);
            double horizDist = Math.hypot(centerX, centerZ);

            float edgeFade = Mth.clamp((float) ((cellSpan * 0.48 - horizDist) / 55.0), 0.0F, 1.0F);
            if (edgeFade <= 0.02F) continue;

            float centerY = (cloudBaseY + (seedC - 0.5F) * 22.0F) - (float) camPos.y;
            float baseW = (28.0F + seedC * 28.0F) * (1.0F + stormIntensity * 0.32F);
            float alpha = Mth.clamp((0.86F + stormIntensity * 0.12F) * edgeFade, 0.0F, 0.96F);

            for (int k = 0; k < 4; k++) {
                float px = centerX + ox[k] * baseW;
                float py = centerY + oy[k] * baseW * 0.65F;
                float pz = centerZ + oz[k] * baseW;
                float pw = baseW * os[k];
                float ph = pw * 0.46F;
                double distSq = px * px + py * py + pz * pz;

                skyPuffs.add(new CloudPuff(
                        px, py, pz, pw, ph,
                        Mth.clamp(baseR * sh[k], 0.0F, 1.0F),
                        Mth.clamp(baseG * sh[k], 0.0F, 1.0F),
                        Mth.clamp(baseB * sh[k], 0.0F, 1.0F),
                        alpha, distSq
                ));
            }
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
