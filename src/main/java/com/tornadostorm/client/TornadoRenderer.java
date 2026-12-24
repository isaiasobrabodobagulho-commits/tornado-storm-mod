package com.tornadostorm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Tornado Storm v2.0 Cinematic 3D Renderer.
 * Features directional vertex shading (fake volumetric lighting), 3-layer funnel,
 * orbiting multi-vortex sub-funnels (EF3-EF5), sculpted 3D supercell mesocyclone dome,
 * volumetric ground debris collar, and sweeping ground inflow wind bands.
 * 100% standard RenderType.entityTranslucent — compatible with mobile GL4ES/MobileGlues/Zink (Helio G99).
 */
public class TornadoRenderer extends EntityRenderer<TornadoEntity> {

    private static final ResourceLocation FUNNEL_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/funnel.png");
    private static final ResourceLocation WALL_CLOUD_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/wall_cloud.png");
    private static final ResourceLocation DEBRIS_RING_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/debris_ring.png");
    private static final ResourceLocation WIND_STREAK_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/wind_streak.png");

    // Normalized sunlight direction for crisp 3D sculptural shading across clouds
    private static final float LIGHT_DIR_X = 0.57F;
    private static final float LIGHT_DIR_Y = 0.56F;
    private static final float LIGHT_DIR_Z = 0.60F;

    public TornadoRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
    }

    @Override
    public boolean shouldRender(TornadoEntity entity, Frustum frustum, double camX, double camY, double camZ) {
        return true;
    }

    @Override
    public void render(TornadoEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        float strength = entity.getVisualStrength(partialTick);
        if (strength <= 0.02F) {
            return;
        }

        TornadoScale scale = entity.getScale();
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int segments = quality.radialSegments;
        int layers = quality.verticalLayers;

        float time = entity.tickCount + partialTick;
        float flashBoost = entity.getFlashTicks() > 0 ? (entity.getFlashTicks() / 6.0F) : 0.0F;
        int renderLight = flashBoost > 0.25F ? LightTexture.FULL_BRIGHT : packedLight;

        // Smooth touchdown descent from wall cloud to ground over first ~2.75s
        float age = entity.getAgeTicks() + partialTick;
        float touchdown = Mth.clamp(age / 55.0F, 0.05F, 1.0F);
        float totalHeight = scale.height;

        float rBase = Mth.clamp(scale.red + flashBoost * 0.42F, 0.0F, 1.0F);
        float gBase = Mth.clamp(scale.green + flashBoost * 0.48F, 0.0F, 1.0F);
        float bBase = Mth.clamp(scale.blue + flashBoost * 0.62F, 0.0F, 1.0F);

        poseStack.pushPose();

        // === 1. MAIN FUNNEL (3 volumetric layers with 3D directional lighting) ===
        VertexConsumer funnelConsumer = bufferSource.getBuffer(RenderType.entityTranslucent(FUNNEL_TEX));

        // 1a. Dense dark inner vortex core
        renderFunnelLayer(
                poseStack, funnelConsumer, scale, segments, layers,
                time, totalHeight, touchdown, strength,
                0.66F, 0.082F + scale.level * 0.016F, 0.034F,
                rBase * 0.62F, gBase * 0.65F, bBase * 0.72F, scale.alpha * 0.94F * strength,
                renderLight, 0.0F, 0.0F, 0.0F, 1.0F
        );

        // 1b. Main sculpted cumulonimbus funnel body
        renderFunnelLayer(
                poseStack, funnelConsumer, scale, segments, layers,
                time, totalHeight, touchdown, strength,
                1.00F, 0.054F + scale.level * 0.012F, 0.022F,
                rBase, gBase, bBase, scale.alpha * 0.72F * strength,
                renderLight, 0.37F, 0.0F, 0.0F, 1.0F
        );

        // 1c. Multi-vortex satellite sub-funnels orbiting major tornadoes (EF3-EF5, on MEDIUM/HIGH)
        if (scale.level >= 3 && quality != TornadoPerformance.Quality.LOW && touchdown > 0.65F) {
            int subCount = scale.level >= 4 ? 3 : 2;
            float subStrength = Mth.clamp((touchdown - 0.65F) / 0.35F, 0.0F, 1.0F) * strength;
            int subSegs = Math.max(8, segments / 2);
            int subLayers = Math.max(7, layers / 2);

            for (int i = 0; i < subCount; i++) {
                float orbitAng = time * (0.048F + scale.level * 0.008F) + i * (Mth.TWO_PI / subCount);
                float orbitDist = scale.baseRadius * (0.88F + 0.16F * Mth.sin(time * 0.05F + i * 2.1F));
                float subHeight = totalHeight * (0.48F + (i % 2) * 0.12F);
                renderSubVortex(
                        poseStack, funnelConsumer, scale, subSegs, subLayers,
                        time, subHeight, subStrength, orbitAng, orbitDist,
                        rBase * 0.85F, gBase * 0.87F, bBase * 0.92F, scale.alpha * 0.62F * subStrength,
                        renderLight, i * 1.9F
                );
            }
        }

        // === 2. FAST OUTER WIND CONDENSATION SHEATH + GROUND INFLOW BANDS ===
        VertexConsumer windConsumer = bufferSource.getBuffer(RenderType.entityTranslucent(WIND_STREAK_TEX));

        // 2a. Translucent sweeping condensation ribbons wrapping the funnel
        renderFunnelLayer(
                poseStack, windConsumer, scale, segments, Math.max(8, layers - 2),
                time, totalHeight * 0.92F, touchdown, strength,
                1.24F, 0.105F + scale.level * 0.018F, 0.042F,
                Math.min(1.0F, rBase * 1.18F), Math.min(1.0F, gBase * 1.20F), Math.min(1.0F, bBase * 1.25F),
                0.42F * strength,
                renderLight, 0.61F, 0.0F, 0.0F, 1.0F
        );

        // 2b. Low-lying inflow wind ribbons spiraling along the ground into the vortex base
        if (touchdown > 0.55F) {
            float inflowStrength = Mth.clamp((touchdown - 0.55F) / 0.45F, 0.0F, 1.0F) * strength;
            renderGroundInflow(
                    poseStack, windConsumer, scale, segments, time, inflowStrength,
                    Math.min(1.0F, rBase * 1.12F), Math.min(1.0F, gBase * 1.12F), Math.min(1.0F, bBase * 1.14F),
                    0.46F * inflowStrength, renderLight
            );
        }

        // === 3. VOLUMETRIC 2-LAYER GROUND DEBRIS CLOUD SKIRT ===
        if (touchdown > 0.50F) {
            float debrisStrength = Mth.clamp((touchdown - 0.50F) / 0.50F, 0.0F, 1.0F) * strength;
            VertexConsumer debrisConsumer = bufferSource.getBuffer(RenderType.entityTranslucent(DEBRIS_RING_TEX));
            float dr = Mth.clamp(scale.debrisRed + flashBoost * 0.25F, 0.0F, 1.0F);
            float dg = Mth.clamp(scale.debrisGreen + flashBoost * 0.25F, 0.0F, 1.0F);
            float db = Mth.clamp(scale.debrisBlue + flashBoost * 0.30F, 0.0F, 1.0F);

            // Dense inner dust bowl
            renderDebrisBowl(
                    poseStack, debrisConsumer, scale, segments, time, debrisStrength,
                    1.0F, 1.0F, dr * 0.84F, dg * 0.82F, db * 0.80F,
                    scale.debrisAlpha * 0.92F * debrisStrength, renderLight, 0.0F
            );
            // Billowy outer swirling debris veil
            renderDebrisBowl(
                    poseStack, debrisConsumer, scale, segments, time, debrisStrength,
                    1.38F, 1.25F, dr * 1.05F, dg * 1.04F, db * 1.02F,
                    scale.debrisAlpha * 0.55F * debrisStrength, renderLight, 1.8F
            );
        }

        // === 4. SCULPTED 3D VOLUMETRIC SUPERCELL / WALL CLOUD DOME ===
        // 4a. 3D sculpted cloud dome (looks thick and dramatic from side AND below!)
        renderSupercellDome(
                poseStack, funnelConsumer, scale, segments, time, totalHeight, strength,
                rBase * 0.72F, gBase * 0.76F, bBase * 0.85F, flashBoost, renderLight
        );

        // 4b. Underside rotating spiral mesocyclone layers
        VertexConsumer wallConsumer = bufferSource.getBuffer(RenderType.entityTranslucent(WALL_CLOUD_TEX));
        renderWallCloudUnderside(
                poseStack, wallConsumer, scale, time, totalHeight, strength,
                rBase * 0.70F, gBase * 0.74F, bBase * 0.84F, flashBoost, renderLight
        );

        poseStack.popPose();
    }

    private void renderFunnelLayer(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                   int segments, int layers, float time, float totalHeight,
                                   float touchdown, float strength,
                                   float radiusMult, float spinSpeed, float climbSpeed,
                                   float r, float g, float b, float baseAlpha,
                                   int light, float uvPhase, float baseOffsetX, float baseOffsetZ, float swayScale) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float spinAngle = time * spinSpeed;
        float vScroll = -time * climbSpeed + uvPhase;
        float minT = 1.0F - touchdown;

        for (int ly = 0; ly < layers; ly++) {
            float f0 = (float) ly / (float) layers;
            float f1 = (float) (ly + 1) / (float) layers;

            float t0 = Mth.lerp(f0, minT, 1.0F);
            float t1 = Mth.lerp(f1, minT, 1.0F);

            float y0 = t0 * totalHeight;
            float y1 = t1 * totalHeight;

            // Layered condensation ripples climbing up the funnel
            float pulse0 = 1.0F + 0.085F * Mth.sin(t0 * 14.0F - time * 0.16F) + 0.04F * Mth.cos(t0 * 25.0F + time * 0.11F);
            float pulse1 = 1.0F + 0.085F * Mth.sin(t1 * 14.0F - time * 0.16F) + 0.04F * Mth.cos(t1 * 25.0F + time * 0.11F);

            float rad0 = getFunnelRadius(scale, t0) * radiusMult * pulse0 * (0.45F + 0.55F * strength);
            float rad1 = getFunnelRadius(scale, t1) * radiusMult * pulse1 * (0.45F + 0.55F * strength);

            // Organic serpentine S-curve sway
            float swayEnv0 = Mth.sin(t0 * Mth.PI) * swayScale;
            float swayEnv1 = Mth.sin(t1 * Mth.PI) * swayScale;

            float offX0 = baseOffsetX + swayEnv0 * scale.swayAmplitude * Mth.sin(t0 * 4.4F - time * 0.055F);
            float offZ0 = baseOffsetZ + swayEnv0 * scale.swayAmplitude * Mth.cos(t0 * 3.6F - time * 0.044F);
            float offX1 = baseOffsetX + swayEnv1 * scale.swayAmplitude * Mth.sin(t1 * 4.4F - time * 0.055F);
            float offZ1 = baseOffsetZ + swayEnv1 * scale.swayAmplitude * Mth.cos(t1 * 3.6F - time * 0.044F);

            float a0 = baseAlpha * edgeFade(f0, t0);
            float a1 = baseAlpha * edgeFade(f1, t1);

            // Vertical storm gradient: brooding dark under wall cloud, dusty lit mid/base
            float vGrad0 = 0.78F + 0.24F * Mth.sin(t0 * Mth.PI * 0.85F);
            float vGrad1 = 0.78F + 0.24F * Mth.sin(t1 * Mth.PI * 0.85F);

            float v0 = t0 * 2.6F + vScroll;
            float v1 = t1 * 2.6F + vScroll;

            float twist0 = spinAngle + t0 * 1.85F;
            float twist1 = spinAngle + t1 * 1.85F;

            for (int seg = 0; seg < segments; seg++) {
                float u0 = (float) seg / (float) segments;
                float u1 = (float) (seg + 1) / (float) segments;

                float ang0a = u0 * Mth.TWO_PI + twist0;
                float ang1a = u1 * Mth.TWO_PI + twist0;
                float ang0b = u0 * Mth.TWO_PI + twist1;
                float ang1b = u1 * Mth.TWO_PI + twist1;

                float c0a = Mth.cos(ang0a), s0a = Mth.sin(ang0a);
                float c1a = Mth.cos(ang1a), s1a = Mth.sin(ang1a);
                float c0b = Mth.cos(ang0b), s0b = Mth.sin(ang0b);
                float c1b = Mth.cos(ang1b), s1b = Mth.sin(ang1b);

                // Subtle 3D bumpy cloud contour per segment so cross-section isn't a sterile cylinder
                float bump0a = 1.0F + 0.06F * Mth.sin(u0 * Mth.TWO_PI * 3.0F + t0 * 8.0F);
                float bump1a = 1.0F + 0.06F * Mth.sin(u1 * Mth.TWO_PI * 3.0F + t0 * 8.0F);
                float bump0b = 1.0F + 0.06F * Mth.sin(u0 * Mth.TWO_PI * 3.0F + t1 * 8.0F);
                float bump1b = 1.0F + 0.06F * Mth.sin(u1 * Mth.TWO_PI * 3.0F + t1 * 8.0F);

                float x00 = offX0 + c0a * rad0 * bump0a;
                float z00 = offZ0 + s0a * rad0 * bump0a;
                float x10 = offX0 + c1a * rad0 * bump1a;
                float z10 = offZ0 + s1a * rad0 * bump1a;
                float x11 = offX1 + c1b * rad1 * bump1b;
                float z11 = offZ1 + s1b * rad1 * bump1b;
                float x01 = offX1 + c0b * rad1 * bump0b;
                float z01 = offZ1 + s0b * rad1 * bump0b;

                // 3D directional lighting per vertex (gives rich sunlit side vs deep storm shadow side!)
                float sh00 = cloudShade(c0a, 0.18F, s0a) * vGrad0;
                float sh10 = cloudShade(c1a, 0.18F, s1a) * vGrad0;
                float sh11 = cloudShade(c1b, 0.18F, s1b) * vGrad1;
                float sh01 = cloudShade(c0b, 0.18F, s0b) * vGrad1;

                addVertex(consumer, mat, normalMat, x00, y0, z00, r * sh00, g * sh00, b * sh00, a0, u0 * 2.0F, v0, c0a, 0.18F, s0a, light);
                addVertex(consumer, mat, normalMat, x10, y0, z10, r * sh10, g * sh10, b * sh10, a0, u1 * 2.0F, v0, c1a, 0.18F, s1a, light);
                addVertex(consumer, mat, normalMat, x11, y1, z11, r * sh11, g * sh11, b * sh11, a1, u1 * 2.0F, v1, c1b, 0.18F, s1b, light);
                addVertex(consumer, mat, normalMat, x01, y1, z01, r * sh01, g * sh01, b * sh01, a1, u0 * 2.0F, v1, c0b, 0.18F, s0b, light);
            }
        }
    }

    /**
     * Renders a sinuous orbiting satellite vortex (multi-vortex structure on EF3-EF5).
     */
    private void renderSubVortex(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                 int segments, int layers, float time, float subHeight,
                                 float strength, float orbitAng, float orbitDist,
                                 float r, float g, float b, float baseAlpha,
                                 int light, float phase) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float spin = time * 0.14F + phase;
        float vScroll = -time * 0.045F + phase;
        float baseRad = Math.max(0.55F, scale.baseRadius * 0.24F);
        float topRad = baseRad * 2.6F;

        for (int ly = 0; ly < layers; ly++) {
            float t0 = (float) ly / (float) layers;
            float t1 = (float) (ly + 1) / (float) layers;

            float y0 = t0 * subHeight;
            float y1 = t1 * subHeight;

            // Sub-vortex spirals around the main funnel and curves inward to merge at the top
            float ang0 = orbitAng + t0 * 1.45F;
            float ang1 = orbitAng + t1 * 1.45F;
            float dist0 = orbitDist * (1.0F - t0 * 0.48F) + Mth.sin(t0 * 5.0F + time * 0.08F + phase) * 0.85F;
            float dist1 = orbitDist * (1.0F - t1 * 0.48F) + Mth.sin(t1 * 5.0F + time * 0.08F + phase) * 0.85F;

            float cx0 = Mth.cos(ang0) * dist0;
            float cz0 = Mth.sin(ang0) * dist0;
            float cx1 = Mth.cos(ang1) * dist1;
            float cz1 = Mth.sin(ang1) * dist1;

            float rad0 = Mth.lerp(t0 * t0, baseRad, topRad) * strength;
            float rad1 = Mth.lerp(t1 * t1, baseRad, topRad) * strength;

            float a0 = baseAlpha * Mth.sin(Mth.clamp(t0, 0.04F, 0.98F) * Mth.PI);
            float a1 = baseAlpha * Mth.sin(Mth.clamp(t1, 0.04F, 0.98F) * Mth.PI);

            float v0 = t0 * 2.2F + vScroll;
            float v1 = t1 * 2.2F + vScroll;

            for (int seg = 0; seg < segments; seg++) {
                float u0 = (float) seg / (float) segments;
                float u1 = (float) (seg + 1) / (float) segments;

                float sa0 = u0 * Mth.TWO_PI + spin;
                float sa1 = u1 * Mth.TWO_PI + spin;
                float c0 = Mth.cos(sa0), s0 = Mth.sin(sa0);
                float c1 = Mth.cos(sa1), s1 = Mth.sin(sa1);

                float sh0 = cloudShade(c0, 0.15F, s0);
                float sh1 = cloudShade(c1, 0.15F, s1);

                addVertex(consumer, mat, normalMat, cx0 + c0 * rad0, y0, cz0 + s0 * rad0, r * sh0, g * sh0, b * sh0, a0, u0, v0, c0, 0.15F, s0, light);
                addVertex(consumer, mat, normalMat, cx0 + c1 * rad0, y0, cz0 + s1 * rad0, r * sh1, g * sh1, b * sh1, a0, u1, v0, c1, 0.15F, s1, light);
                addVertex(consumer, mat, normalMat, cx1 + c1 * rad1, y1, cz1 + s1 * rad1, r * sh1, g * sh1, b * sh1, a1, u1, v1, c1, 0.15F, s1, light);
                addVertex(consumer, mat, normalMat, cx1 + c0 * rad1, y1, cz1 + s0 * rad1, r * sh0, g * sh0, b * sh0, a1, u0, v1, c0, 0.15F, s0, light);
            }
        }
    }

    /**
     * Volumetric sculpted debris bowl / skirt around the base of the funnel.
     */
    private void renderDebrisBowl(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                  int segments, float time, float debrisStrength,
                                  float radScale, float heightScale,
                                  float r, float g, float b, float alpha,
                                  int light, float phase) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float totalH = (4.2F + scale.level * 2.5F) * heightScale;
        float baseR = scale.baseRadius * radScale * debrisStrength;

        // 4 vertical rings creating a thick, curved, turbulent dust collar
        float[] yFrac = {0.02F, 0.28F, 0.65F, 1.00F};
        float[] rMult = {1.35F, 2.35F, 2.15F, 1.30F};
        float[] aMult = {0.72F, 1.00F, 0.68F, 0.04F};
        float[] vCoord = {0.04F, 0.36F, 0.72F, 0.98F};

        float spin = time * (0.105F + scale.level * 0.018F) + phase;

        for (int band = 0; band < 3; band++) {
            float y0 = yFrac[band] * totalH;
            float y1 = yFrac[band + 1] * totalH;
            float rad0 = baseR * rMult[band];
            float rad1 = baseR * rMult[band + 1];
            float a0 = alpha * aMult[band];
            float a1 = alpha * aMult[band + 1];
            float v0 = vCoord[band];
            float v1 = vCoord[band + 1];

            for (int seg = 0; seg < segments; seg++) {
                float u0 = (float) seg / (float) segments;
                float u1 = (float) (seg + 1) / (float) segments;

                float ang0 = u0 * Mth.TWO_PI + spin + band * 0.18F;
                float ang1 = u1 * Mth.TWO_PI + spin + band * 0.18F;

                float c0 = Mth.cos(ang0), s0 = Mth.sin(ang0);
                float c1 = Mth.cos(ang1), s1 = Mth.sin(ang1);

                // Billowy edge irregularity
                float puff0 = 1.0F + 0.10F * Mth.sin(u0 * Mth.TWO_PI * 4.0F + time * 0.12F + phase);
                float puff1 = 1.0F + 0.10F * Mth.sin(u1 * Mth.TWO_PI * 4.0F + time * 0.12F + phase);

                float sh0 = cloudShade(c0, 0.25F, s0);
                float sh1 = cloudShade(c1, 0.25F, s1);

                addVertex(consumer, mat, normalMat, c0 * rad0 * puff0, y0, s0 * rad0 * puff0, r * sh0, g * sh0, b * sh0, a0, u0 * 2.0F, v0, c0, 0.25F, s0, light);
                addVertex(consumer, mat, normalMat, c1 * rad0 * puff1, y0, s1 * rad0 * puff1, r * sh1, g * sh1, b * sh1, a0, u1 * 2.0F, v0, c1, 0.25F, s1, light);
                addVertex(consumer, mat, normalMat, c1 * rad1 * puff1, y1, s1 * rad1 * puff1, r * sh1, g * sh1, b * sh1, a1, u1 * 2.0F, v1, c1, 0.25F, s1, light);
                addVertex(consumer, mat, normalMat, c0 * rad1 * puff0, y1, s0 * rad1 * puff0, r * sh0, g * sh0, b * sh0, a1, u0 * 2.0F, v1, c0, 0.25F, s0, light);
            }
        }
    }

    /**
     * Sweeping low-altitude inflow wind streaks pulled across the ground toward the funnel.
     */
    private void renderGroundInflow(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                    int segments, float time, float inflowStrength,
                                    float r, float g, float b, float alpha, int light) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float innerR = scale.baseRadius * 1.15F * inflowStrength;
        float outerR = scale.baseRadius * 3.35F * inflowStrength;
        float spin = time * (0.115F + scale.level * 0.02F);

        for (int seg = 0; seg < segments; seg++) {
            float u0 = (float) seg / (float) segments;
            float u1 = (float) (seg + 1) / (float) segments;

            float ang0In = u0 * Mth.TWO_PI + spin + 0.55F;
            float ang1In = u1 * Mth.TWO_PI + spin + 0.55F;
            float ang0Out = u0 * Mth.TWO_PI + spin;
            float ang1Out = u1 * Mth.TWO_PI + spin;

            float x0In = Mth.cos(ang0In) * innerR;
            float z0In = Mth.sin(ang0In) * innerR;
            float x1In = Mth.cos(ang1In) * innerR;
            float z1In = Mth.sin(ang1In) * innerR;

            float x0Out = Mth.cos(ang0Out) * outerR;
            float z0Out = Mth.sin(ang0Out) * outerR;
            float x1Out = Mth.cos(ang1Out) * outerR;
            float z1Out = Mth.sin(ang1Out) * outerR;

            addVertex(consumer, mat, normalMat, x0In, 1.35F, z0In, r, g, b, alpha, u0 * 2.0F, 0.2F, 0.0F, 1.0F, 0.0F, light);
            addVertex(consumer, mat, normalMat, x1In, 1.35F, z1In, r, g, b, alpha, u1 * 2.0F, 0.2F, 0.0F, 1.0F, 0.0F, light);
            addVertex(consumer, mat, normalMat, x1Out, 0.25F, z1Out, r, g, b, 0.02F, u1 * 2.0F, 0.9F, 0.0F, 1.0F, 0.0F, light);
            addVertex(consumer, mat, normalMat, x0Out, 0.25F, z0Out, r, g, b, 0.02F, u0 * 2.0F, 0.9F, 0.0F, 1.0F, 0.0F, light);
        }
    }

    /**
     * Sculpted 3D Volumetric Supercell / Mesocyclone Dome overhead.
     * Gives real thick storm cloud volume when viewed from the ground, the side, or afar.
     */
    private void renderSupercellDome(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                     int segments, float time, float totalHeight, float strength,
                                     float r, float g, float b, float flashBoost, int light) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float maxR = scale.wallCloudRadius * (0.45F + 0.55F * strength);
        float domeThickness = 7.0F + scale.level * 2.8F;
        float baseY = totalHeight - domeThickness * 0.28F;

        // 5 sculpted profile rings: narrow lowered wall-cloud collar -> wide overhanging storm shelf -> rounded top
        float[] yOffsets = {0.0F, domeThickness * 0.25F, domeThickness * 0.58F, domeThickness * 0.88F, domeThickness * 1.15F};
        float[] rProfile = {0.42F, 0.82F, 1.08F, 0.92F, 0.46F};
        float[] aProfile = {0.10F, 0.78F, 0.88F, 0.70F, 0.05F};
        float[] shadeVert = {0.62F, 0.74F, 0.90F, 1.06F, 1.14F};

        float spin = time * (0.011F + scale.level * 0.002F);

        for (int ring = 0; ring < 4; ring++) {
            float y0 = baseY + yOffsets[ring];
            float y1 = baseY + yOffsets[ring + 1];
            float rad0 = maxR * rProfile[ring];
            float rad1 = maxR * rProfile[ring + 1];
            float a0 = aProfile[ring] * strength;
            float a1 = aProfile[ring + 1] * strength;
            float sv0 = shadeVert[ring];
            float sv1 = shadeVert[ring + 1];

            float v0 = ring * 0.32F - time * 0.004F;
            float v1 = (ring + 1) * 0.32F - time * 0.004F;

            for (int seg = 0; seg < segments; seg++) {
                float u0 = (float) seg / (float) segments;
                float u1 = (float) (seg + 1) / (float) segments;

                float ang0 = u0 * Mth.TWO_PI + spin;
                float ang1 = u1 * Mth.TWO_PI + spin;
                float c0 = Mth.cos(ang0), s0 = Mth.sin(ang0);
                float c1 = Mth.cos(ang1), s1 = Mth.sin(ang1);

                // Cumulonimbus bumpy lobes around the storm shelf
                float lobe0 = 1.0F + 0.09F * Mth.sin(u0 * Mth.TWO_PI * 5.0F + ring * 1.2F);
                float lobe1 = 1.0F + 0.09F * Mth.sin(u1 * Mth.TWO_PI * 5.0F + ring * 1.2F);

                float ny0 = ring < 2 ? -0.35F : 0.45F;
                float ny1 = ring < 1 ? -0.35F : 0.55F;

                float sh00 = cloudShade(c0, ny0, s0) * sv0 + flashBoost * 0.35F;
                float sh10 = cloudShade(c1, ny0, s1) * sv0 + flashBoost * 0.35F;
                float sh11 = cloudShade(c1, ny1, s1) * sv1 + flashBoost * 0.35F;
                float sh01 = cloudShade(c0, ny1, s0) * sv1 + flashBoost * 0.35F;

                addVertex(consumer, mat, normalMat, c0 * rad0 * lobe0, y0, s0 * rad0 * lobe0, r * sh00, g * sh00, b * sh00, a0, u0 * 3.0F, v0, c0, ny0, s0, light);
                addVertex(consumer, mat, normalMat, c1 * rad0 * lobe1, y0, s1 * rad0 * lobe1, r * sh10, g * sh10, b * sh10, a0, u1 * 3.0F, v0, c1, ny0, s1, light);
                addVertex(consumer, mat, normalMat, c1 * rad1 * lobe1, y1, s1 * rad1 * lobe1, r * sh11, g * sh11, b * sh11, a1, u1 * 3.0F, v1, c1, ny1, s1, light);
                addVertex(consumer, mat, normalMat, c0 * rad1 * lobe0, y1, s0 * rad1 * lobe0, r * sh01, g * sh01, b * sh01, a1, u0 * 3.0F, v1, c0, ny1, s0, light);
            }
        }
    }

    /**
     * Underside rotating spiral mesocyclone layers visible when looking up into the storm.
     */
    private void renderWallCloudUnderside(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                          float time, float totalHeight, float strength,
                                          float r, float g, float b, float flashBoost, int light) {
        float[] heights = {totalHeight - 1.6F, totalHeight + 1.4F, totalHeight + 5.2F};
        float[] scales = {0.68F, 1.00F, 1.24F};
        float[] alphas = {0.82F, 0.90F, 0.65F};
        float[] speeds = {0.020F, 0.013F, -0.009F};

        for (int i = 0; i < 3; i++) {
            float radius = scale.wallCloudRadius * scales[i] * (0.45F + 0.55F * strength);
            float y = heights[i];
            float rot = time * speeds[i] * (1.0F + scale.level * 0.16F);
            float a = alphas[i] * strength;
            float shade = (0.72F + i * 0.12F) + (i == 0 ? flashBoost * 0.45F : flashBoost * 0.25F);

            poseStack.pushPose();
            poseStack.translate(0.0, y, 0.0);

            PoseStack.Pose pose = poseStack.last();
            Matrix4f mat = pose.pose();
            Matrix3f normalMat = pose.normal();

            float cos = Mth.cos(rot);
            float sin = Mth.sin(rot);

            float x0 = (-radius) * cos - (-radius) * sin;
            float z0 = (-radius) * sin + (-radius) * cos;
            float x1 = (radius) * cos - (-radius) * sin;
            float z1 = (radius) * sin + (-radius) * cos;
            float x2 = (radius) * cos - (radius) * sin;
            float z2 = (radius) * sin + (radius) * cos;
            float x3 = (-radius) * cos - (radius) * sin;
            float z3 = (-radius) * sin + (radius) * cos;

            float cr = Mth.clamp(r * shade, 0.0F, 1.0F);
            float cg = Mth.clamp(g * shade, 0.0F, 1.0F);
            float cb = Mth.clamp(b * shade, 0.0F, 1.0F);

            addVertex(consumer, mat, normalMat, x0, 0.0F, z0, cr, cg, cb, a, 0.0F, 0.0F, 0.0F, -1.0F, 0.0F, light);
            addVertex(consumer, mat, normalMat, x1, 0.0F, z1, cr, cg, cb, a, 1.0F, 0.0F, 0.0F, -1.0F, 0.0F, light);
            addVertex(consumer, mat, normalMat, x2, 0.0F, z2, cr, cg, cb, a, 1.0F, 1.0F, 0.0F, -1.0F, 0.0F, light);
            addVertex(consumer, mat, normalMat, x3, 0.0F, z3, cr, cg, cb, a, 0.0F, 1.0F, 0.0F, -1.0F, 0.0F, light);

            poseStack.popPose();
        }
    }

    /**
     * Directional hemisphere shading giving crisp 3D sculptural volume without custom shaders.
     */
    private static float cloudShade(float nx, float ny, float nz) {
        float dot = nx * LIGHT_DIR_X + ny * LIGHT_DIR_Y + nz * LIGHT_DIR_Z;
        // Soft wrapped diffuse (0.58 in deep shadow -> 1.16 on sunlit crest)
        return Mth.clamp(0.84F + dot * 0.34F, 0.56F, 1.18F);
    }

    private static float getFunnelRadius(TornadoScale scale, float t) {
        float clamped = Mth.clamp(t, 0.0F, 1.0F);
        // More dramatic wide-wedge profile on EF4/EF5, graceful rope/cone flare on EF0-EF3
        double power = scale.level >= 4 ? 1.38 : 1.72;
        float curve = (float) Math.pow(clamped, power);
        return Mth.lerp(curve, scale.baseRadius, scale.topRadius);
    }

    private static float edgeFade(float layerFrac, float heightT) {
        float topFade = heightT > 0.90F ? Mth.clamp((1.0F - heightT) / 0.10F, 0.15F, 1.0F) : 1.0F;
        float bottomFade = layerFrac < 0.08F ? Mth.clamp(layerFrac / 0.08F, 0.35F, 1.0F) : 1.0F;
        return topFade * bottomFade;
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

    @Override
    public ResourceLocation getTextureLocation(TornadoEntity entity) {
        return FUNNEL_TEX;
    }
}
