package com.tornadostorm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.tornado.TornadoScale;
import com.tornadostorm.tornado.TornadoType;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Tornado Storm v5.0.0 Unified Multi-Morphology Funnel Geometry Renderer.
 *
 * Supports all 5 realistic tornado morphologies:
 * - ROPE: slender serpentine S-curve funnel, pale luminous white-grey condensation
 * - CONE: classic elegant flaring cone narrowing gracefully to the dust foot (Photo 4!)
 * - STOVEPIPE: thick, muscular, nearly vertical turbulent column
 * - WEDGE: colossal dark wall-of-cloud monster nearly as wide at ground as at cloud base
 * - MULTI_VORTEX: broad violent core orbited by 3-5 asymmetric sinuous suction sub-vortices
 *
 * EntityRenderer.render() is intentionally a no-op: ALL tornadoes (0..950 blocks)
 * are rendered in TornadoSkyRenderer's single unified, depth-ordered pipeline.
 */
public class TornadoRenderer extends EntityRenderer<TornadoEntity> {

    public static final ResourceLocation FUNNEL_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/funnel.png");

    // Consistent directional sunlight vector (evaluated purely on CPU, zero double-lighting)
    private static final float LIGHT_DIR_X = 0.56F;
    private static final float LIGHT_DIR_Y = 0.52F;
    private static final float LIGHT_DIR_Z = 0.64F;

    public TornadoRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
    }

    @Override
    public boolean shouldRender(TornadoEntity entity, Frustum frustum, double camX, double camY, double camZ) {
        return false;
    }

    @Override
    public void render(TornadoEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        // Intentional no-op: unified rendering happens in TornadoSkyRenderer
    }

    /**
     * Direct responsive mapping of TornadoEntity's 0..1 descentProgress (NO double-smoothstep!).
     * Begins visibly protruding from the wall cloud immediately (0.14 at t=0 -> 0.28 at ~1s -> 1.0 at touchdown)
     * so the descent animation is fluid, continuous, and immediately visible from second 0.5!
     */
    public static float computeTouchdown(float descentProgress) {
        float clamped = Mth.clamp(descentProgress, 0.0F, 1.0F);
        // Gentle linear-ease mapping synchronized so touchdown reaches ~0.88 when ground physics engage at 0.78
        return Mth.lerp(clamped, 0.16F, 1.0F);
    }

    /**
     * Morphology-aware centerline offset X at normalized height t in [0, 1].
     * Shared with TornadoSkyRenderer so condensation collar & veil puffs hug the funnel accurately.
     */
    public static float getFunnelOffsetX(TornadoScale scale, TornadoType type, float t, float animTime) {
        TornadoType effType = type != null ? type : TornadoType.CONE;
        float swayEnv = Mth.sin(t * Mth.PI);
        float amp = scale.swayAmplitude * effType.swayMult;
        if (effType == TornadoType.ROPE) {
            float primary = Mth.sin(t * 5.2F - animTime * 0.044F);
            float secondary = 0.42F * Mth.sin(t * 8.6F + animTime * 0.062F);
            float lean = (1.0F - t) * (1.0F - t) * 2.2F * Mth.sin(animTime * 0.018F);
            return swayEnv * amp * (primary + secondary) + lean;
        }
        return swayEnv * amp * Mth.sin(t * 4.2F - animTime * 0.048F);
    }

    /**
     * Morphology-aware centerline offset Z at normalized height t in [0, 1].
     */
    public static float getFunnelOffsetZ(TornadoScale scale, TornadoType type, float t, float animTime) {
        TornadoType effType = type != null ? type : TornadoType.CONE;
        float swayEnv = Mth.sin(t * Mth.PI);
        float amp = scale.swayAmplitude * effType.swayMult;
        if (effType == TornadoType.ROPE) {
            float primary = Mth.cos(t * 4.6F - animTime * 0.038F);
            float secondary = 0.40F * Mth.cos(t * 7.8F - animTime * 0.055F);
            float lean = (1.0F - t) * (1.0F - t) * 2.2F * Mth.cos(animTime * 0.015F);
            return swayEnv * amp * (primary + secondary) + lean;
        }
        return swayEnv * amp * Mth.cos(t * 3.5F - animTime * 0.039F);
    }

    public static float getFunnelOffsetX(TornadoScale scale, float t, float animTime) {
        return getFunnelOffsetX(scale, TornadoType.CONE, t, animTime);
    }

    public static float getFunnelOffsetZ(TornadoScale scale, float t, float animTime) {
        return getFunnelOffsetZ(scale, TornadoType.CONE, t, animTime);
    }

    /**
     * Renders the unified multi-layer swirling funnel with morphology-specific silhouette,
     * smooth immediate-emergence descent from the wall cloud, outward CCW backface culling, COLOR_WRITE,
     * and progressive aerial perspective haze.
     */
    public static void renderUnifiedFunnel(PoseStack poseStack, MultiBufferSource bufferSource,
                                           TornadoScale scale, TornadoType type,
                                           float descentProgress, float animTime,
                                           float strength, float flashBoost,
                                           float fogR, float fogG, float fogB,
                                           float aerialHaze, float baseHorizonFade,
                                           boolean distantLod) {
        if (strength <= 0.02F) {
            return;
        }
        TornadoType effType = type != null ? type : TornadoType.CONE;

        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int segments = distantLod ? Math.max(12, quality.radialSegments - 6) : Math.min(32, quality.radialSegments + 4);
        int layers = distantLod ? Math.max(10, quality.verticalLayers - 5) : Math.min(28, quality.verticalLayers + 2);
        if (effType == TornadoType.ROPE && !distantLod) {
            layers = Math.min(30, layers + 4);
        }

        float spinMult = (0.68F + scale.level * 0.36F + (scale.level >= 4 ? (scale.level - 3) * 0.30F : 0.0F))
                * (effType == TornadoType.ROPE ? 1.25F : (effType == TornadoType.WEDGE ? 0.78F : 1.0F));
        float touchdown = computeTouchdown(descentProgress);
        float totalHeight = scale.height;

        // Visible condensation density right from the start of descent (no dead invisible period!)
        float formAlpha = 0.72F + 0.28F * touchdown;
        float effStrength = strength * formAlpha;

        // Morphology-calibrated condensation coloration (Photo 4 smooth white-grey cone, pale rope, brooding wedge!)
        float toneBoost = switch (effType) {
            case ROPE -> 1.26F;
            case CONE -> 1.15F;
            case STOVEPIPE -> 0.98F;
            case WEDGE -> 0.82F;
            case MULTI_VORTEX -> 0.90F;
        };

        float rBase = Mth.clamp(scale.red * toneBoost + flashBoost * 0.24F, 0.18F, 0.96F);
        float gBase = Mth.clamp(scale.green * toneBoost + flashBoost * 0.28F, 0.20F, 0.97F);
        float bBase = Mth.clamp(scale.blue * toneBoost + flashBoost * 0.36F, 0.23F, 1.00F);

        float coreAlphaBoost = effType == TornadoType.WEDGE ? 1.08F : (effType == TornadoType.ROPE ? 0.98F : 1.00F);
        float outerRadiusMult = effType == TornadoType.WEDGE ? 1.26F : (effType == TornadoType.ROPE ? 1.18F : 1.20F);
        float outerAlpha = effType == TornadoType.WEDGE ? 0.42F : (effType == TornadoType.STOVEPIPE ? 0.36F : 0.32F);

        VertexConsumer funnelConsumer = bufferSource.getBuffer(ModRenderTypes.volumetricFunnelCulled(FUNNEL_TEX));

        poseStack.pushPose();

        // 1a. Dense inner vortex core (outward CCW, backface-culled, COLOR_WRITE -> zero rips!)
        renderFunnelLayer(
                poseStack, funnelConsumer, scale, effType, segments, layers,
                animTime, totalHeight, touchdown, strength,
                0.73F, 0.064F * spinMult, 0.026F * spinMult,
                rBase * 0.76F, gBase * 0.79F, bBase * 0.84F,
                Math.min(0.96F, scale.alpha * 0.92F * coreAlphaBoost * effStrength),
                fogR, fogG, fogB, aerialHaze, baseHorizonFade, 0.0F
        );

        // 1b. Main sculpted turbulent condensation funnel body
        renderFunnelLayer(
                poseStack, funnelConsumer, scale, effType, segments, layers,
                animTime, totalHeight, touchdown, strength,
                1.00F, 0.044F * spinMult, 0.019F * spinMult,
                rBase * 0.98F, gBase * 1.00F, bBase * 1.03F,
                Math.min(0.92F, scale.alpha * 0.70F * coreAlphaBoost * effStrength),
                fogR, fogG, fogB, aerialHaze, baseHorizonFade, 0.37F
        );

        // 1c. Soft outer misty condensation sheath (organic feathered silhouette!)
        if (!distantLod || effType == TornadoType.WEDGE || scale.level >= 3) {
            renderFunnelLayer(
                    poseStack, funnelConsumer, scale, effType, segments, Math.max(8, layers - 4),
                    animTime, totalHeight * 0.97F, touchdown, strength,
                    outerRadiusMult, 0.076F * spinMult, 0.032F * spinMult,
                    Math.min(1.0F, rBase * 1.14F), Math.min(1.0F, gBase * 1.16F), Math.min(1.0F, bBase * 1.20F),
                    outerAlpha * effStrength,
                    fogR, fogG, fogB, aerialHaze, baseHorizonFade, 0.63F
            );
        }

        // 1d. Orbiting asymmetric sinuous suction sub-vortices!
        boolean isMultiVortex = effType == TornadoType.MULTI_VORTEX;
        boolean allowSubVortices = (isMultiVortex && touchdown > 0.50F)
                || (!distantLod && effType != TornadoType.ROPE && scale.level >= 4
                && quality != TornadoPerformance.Quality.LOW && touchdown > 0.76F);

        if (allowSubVortices) {
            int subCount;
            if (isMultiVortex) {
                int baseSubs = Math.max(3, effType.subVortexCount);
                if (scale.level >= 5 && quality == TornadoPerformance.Quality.HIGH) {
                    subCount = 5;
                } else if (quality == TornadoPerformance.Quality.LOW) {
                    subCount = 3;
                } else {
                    subCount = Math.min(5, baseSubs);
                }
            } else {
                subCount = 2;
            }

            float subThreshold = isMultiVortex ? 0.50F : 0.76F;
            float subStrength = smoothstep(subThreshold, 0.98F, touchdown) * strength;
            int subSegs = Math.max(10, segments / 2);
            int subLayers = Math.max(10, (layers * 2) / 3);

            float parentBaseR = scale.baseRadius * effType.baseRadiusMult;
            // Irregular angular spacing + varying speeds/heights/radii so sub-vortices look organic, never symmetric tusks!
            for (int i = 0; i < subCount; i++) {
                float speedVar = 0.84F + ((i * 37) % 10) * 0.036F;
                float phaseJitter = (i * 1.61803F) * Mth.TWO_PI;
                float orbitAng = animTime * (0.044F * spinMult * speedVar) + phaseJitter;
                float orbitDist = parentBaseR * ((isMultiVortex ? (0.76F + (i % 3) * 0.16F) : 0.80F)
                        + 0.24F * Mth.sin(animTime * 0.055F + i * 2.3F));
                float subHeight = totalHeight * (isMultiVortex ? (0.48F + ((i * 29) % 10) * 0.038F) : (0.42F + (i % 2) * 0.10F));
                renderSubVortex(
                        poseStack, funnelConsumer, scale, effType, subSegs, subLayers,
                        animTime, subHeight, touchdown, subStrength, orbitAng, orbitDist, spinMult * speedVar,
                        rBase * (0.88F + (i % 2) * 0.08F), gBase * (0.90F + (i % 2) * 0.08F), bBase * (0.94F + (i % 2) * 0.06F),
                        Math.min(0.78F, scale.alpha * (isMultiVortex ? 0.62F : 0.46F) * subStrength),
                        fogR, fogG, fogB, aerialHaze, baseHorizonFade, i * 2.31F, isMultiVortex
                );
            }
        }

        poseStack.popPose();
    }

    private static void renderFunnelLayer(PoseStack poseStack, VertexConsumer consumer,
                                          TornadoScale scale, TornadoType type,
                                          int segments, int layers, float animTime, float totalHeight,
                                          float touchdown, float strength,
                                          float radiusMult, float spinSpeed, float climbSpeed,
                                          float r, float g, float b, float baseAlpha,
                                          float fogR, float fogG, float fogB,
                                          float aerialHaze, float baseHorizonFade, float uvPhase) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float spinAngle = animTime * spinSpeed;
        float vScroll = -animTime * climbSpeed + uvPhase;
        float minT = 1.0F - touchdown;
        float widthScale = 0.62F + 0.38F * strength;
        float turbAmp = (type == TornadoType.STOVEPIPE || type == TornadoType.WEDGE) ? 0.085F : 0.055F;

        for (int ly = 0; ly < layers; ly++) {
            float f0 = (float) ly / (float) layers;
            float f1 = (float) (ly + 1) / (float) layers;

            float t0 = Mth.lerp(f0, minT, 1.0F);
            float t1 = Mth.lerp(f1, minT, 1.0F);

            float y0 = t0 * totalHeight;
            float y1 = t1 * totalHeight;

            float pulse0 = 1.0F + turbAmp * Mth.sin(t0 * 13.0F - animTime * 0.14F)
                    + (turbAmp * 0.52F) * Mth.cos(t0 * 23.0F + animTime * 0.09F);
            float pulse1 = 1.0F + turbAmp * Mth.sin(t1 * 13.0F - animTime * 0.14F)
                    + (turbAmp * 0.52F) * Mth.cos(t1 * 23.0F + animTime * 0.09F);

            // Narrow pointed condensation tip while descending through mid-air (touchdown < 0.96)
            float tipTaper0 = touchdown < 0.96F
                    ? Mth.lerp(smoothstep(0.0F, 0.35F, f0), 0.14F + 0.86F * touchdown, 1.0F)
                    : 1.0F;
            float tipTaper1 = touchdown < 0.96F
                    ? Mth.lerp(smoothstep(0.0F, 0.35F, f1), 0.14F + 0.86F * touchdown, 1.0F)
                    : 1.0F;

            float rad0 = scale.getFunnelRadiusAt(t0, type) * radiusMult * pulse0 * widthScale * tipTaper0;
            float rad1 = scale.getFunnelRadiusAt(t1, type) * radiusMult * pulse1 * widthScale * tipTaper1;

            float offX0 = getFunnelOffsetX(scale, type, t0, animTime);
            float offZ0 = getFunnelOffsetZ(scale, type, t0, animTime);
            float offX1 = getFunnelOffsetX(scale, type, t1, animTime);
            float offZ1 = getFunnelOffsetZ(scale, type, t1, animTime);

            float a0 = baseAlpha * edgeFade(f0, t0, touchdown, baseHorizonFade);
            float a1 = baseAlpha * edgeFade(f1, t1, touchdown, baseHorizonFade);
            if (a0 <= 0.004F && a1 <= 0.004F) {
                continue;
            }

            float vGrad0 = 0.80F + 0.22F * Mth.sin(t0 * Mth.PI * 0.88F);
            float vGrad1 = 0.80F + 0.22F * Mth.sin(t1 * Mth.PI * 0.88F);

            float haze0 = Mth.clamp(aerialHaze * (1.12F - t0 * 0.20F), 0.0F, 0.82F);
            float haze1 = Mth.clamp(aerialHaze * (1.12F - t1 * 0.20F), 0.0F, 0.82F);

            float v0 = t0 * (type == TornadoType.WEDGE ? 2.0F : 2.6F) + vScroll;
            float v1 = t1 * (type == TornadoType.WEDGE ? 2.0F : 2.6F) + vScroll;

            float twist0 = spinAngle + t0 * (type == TornadoType.ROPE ? 3.2F : 2.2F);
            float twist1 = spinAngle + t1 * (type == TornadoType.ROPE ? 3.2F : 2.2F);

            float bumpScale = type == TornadoType.WEDGE ? 0.072F : 0.048F;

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

                float bump0a = 1.0F + bumpScale * Mth.sin(u0 * Mth.TWO_PI * 3.0F + t0 * 7.5F);
                float bump1a = 1.0F + bumpScale * Mth.sin(u1 * Mth.TWO_PI * 3.0F + t0 * 7.5F);
                float bump0b = 1.0F + bumpScale * Mth.sin(u0 * Mth.TWO_PI * 3.0F + t1 * 7.5F);
                float bump1b = 1.0F + bumpScale * Mth.sin(u1 * Mth.TWO_PI * 3.0F + t1 * 7.5F);

                float x00 = offX0 + c0a * rad0 * bump0a;
                float z00 = offZ0 + s0a * rad0 * bump0a;
                float x10 = offX0 + c1a * rad0 * bump1a;
                float z10 = offZ0 + s1a * rad0 * bump1a;
                float x11 = offX1 + c1b * rad1 * bump1b;
                float z11 = offZ1 + s1b * rad1 * bump1b;
                float x01 = offX1 + c0b * rad1 * bump0b;
                float z01 = offZ1 + s0b * rad1 * bump0b;

                float sh00 = cloudShade(c0a, 0.16F, s0a) * vGrad0;
                float sh10 = cloudShade(c1a, 0.16F, s1a) * vGrad0;
                float sh11 = cloudShade(c1b, 0.16F, s1b) * vGrad1;
                float sh01 = cloudShade(c0b, 0.16F, s0b) * vGrad1;

                float r00 = Mth.lerp(haze0, r * sh00, fogR);
                float g00 = Mth.lerp(haze0, g * sh00, fogG);
                float b00 = Mth.lerp(haze0, b * sh00, fogB);

                float r10 = Mth.lerp(haze0, r * sh10, fogR);
                float g10 = Mth.lerp(haze0, g * sh10, fogG);
                float b10 = Mth.lerp(haze0, b * sh10, fogB);

                float r11 = Mth.lerp(haze1, r * sh11, fogR);
                float g11 = Mth.lerp(haze1, g * sh11, fogG);
                float b11 = Mth.lerp(haze1, b * sh11, fogB);

                float r01 = Mth.lerp(haze1, r * sh01, fogR);
                float g01 = Mth.lerp(haze1, g * sh01, fogG);
                float b01 = Mth.lerp(haze1, b * sh01, fogB);

                // TRUE OUTWARD CCW winding: (ang0, y0) -> (ang0, y1) -> (ang1, y1) -> (ang1, y0)
                addBlockVertex(consumer, mat, normalMat, x00, y0, z00, r00, g00, b00, a0, u0 * 2.0F, v0, c0a, 0.16F, s0a);
                addBlockVertex(consumer, mat, normalMat, x01, y1, z01, r01, g01, b01, a1, u0 * 2.0F, v1, c0b, 0.16F, s0b);
                addBlockVertex(consumer, mat, normalMat, x11, y1, z11, r11, g11, b11, a1, u1 * 2.0F, v1, c1b, 0.16F, s1b);
                addBlockVertex(consumer, mat, normalMat, x10, y0, z10, r10, g10, b10, a0, u1 * 2.0F, v0, c1a, 0.16F, s1a);
            }
        }
    }

    private static void renderSubVortex(PoseStack poseStack, VertexConsumer consumer,
                                        TornadoScale scale, TornadoType type,
                                        int segments, int layers, float animTime, float subHeight,
                                        float touchdown, float strength, float orbitAng, float orbitDist,
                                        float spinMult, float r, float g, float b, float baseAlpha,
                                        float fogR, float fogG, float fogB,
                                        float aerialHaze, float baseHorizonFade, float phase,
                                        boolean prominent) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float spin = animTime * 0.115F * spinMult + phase;
        float vScroll = -animTime * 0.040F * spinMult + phase;
        float baseRad = Math.max(0.45F, scale.baseRadius * (prominent ? 0.22F : 0.18F));
        float topRad = baseRad * (prominent ? 2.4F : 2.1F);
        float minY = (1.0F - touchdown) * subHeight * 0.65F;

        for (int ly = 0; ly < layers; ly++) {
            float t0 = (float) ly / (float) layers;
            float t1 = (float) (ly + 1) / (float) layers;

            float y0 = Mth.lerp(t0, minY, subHeight);
            float y1 = Mth.lerp(t1, minY, subHeight);

            float hFrac0 = Mth.clamp(y0 / Math.max(1.0F, scale.height), 0.0F, 1.0F);
            float hFrac1 = Mth.clamp(y1 / Math.max(1.0F, scale.height), 0.0F, 1.0F);
            float parentOffX0 = getFunnelOffsetX(scale, type, hFrac0, animTime);
            float parentOffZ0 = getFunnelOffsetZ(scale, type, hFrac0, animTime);
            float parentOffX1 = getFunnelOffsetX(scale, type, hFrac1, animTime);
            float parentOffZ1 = getFunnelOffsetZ(scale, type, hFrac1, animTime);

            // Organic sinuous corkscrew wrapping tightly around the parent column (never rigid straight tusks!)
            float ang0 = orbitAng + t0 * 2.85F + 0.35F * Mth.sin(t0 * 6.5F + animTime * 0.07F + phase);
            float ang1 = orbitAng + t1 * 2.85F + 0.35F * Mth.sin(t1 * 6.5F + animTime * 0.07F + phase);
            float dist0 = orbitDist * (0.95F - t0 * 0.45F) + Mth.sin(t0 * 7.0F - animTime * 0.095F + phase) * (prominent ? 1.8F : 0.9F);
            float dist1 = orbitDist * (0.95F - t1 * 0.45F) + Mth.sin(t1 * 7.0F - animTime * 0.095F + phase) * (prominent ? 1.8F : 0.9F);

            float cx0 = parentOffX0 + Mth.cos(ang0) * dist0;
            float cz0 = parentOffZ0 + Mth.sin(ang0) * dist0;
            float cx1 = parentOffX1 + Mth.cos(ang1) * dist1;
            float cz1 = parentOffZ1 + Mth.sin(ang1) * dist1;

            float pulse0 = 1.0F + 0.14F * Mth.sin(t0 * 11.0F - animTime * 0.12F + phase);
            float pulse1 = 1.0F + 0.14F * Mth.sin(t1 * 11.0F - animTime * 0.12F + phase);
            float rad0 = Mth.lerp(t0 * t0, baseRad, topRad) * strength * pulse0;
            float rad1 = Mth.lerp(t1 * t1, baseRad, topRad) * strength * pulse1;

            float bFade0 = Mth.lerp(baseHorizonFade, 1.0F, smoothstep(0.0F, 0.22F, t0));
            float bFade1 = Mth.lerp(baseHorizonFade, 1.0F, smoothstep(0.0F, 0.22F, t1));
            float a0 = baseAlpha * Mth.sin(t0 * Mth.PI) * bFade0;
            float a1 = baseAlpha * Mth.sin(t1 * Mth.PI) * bFade1;

            float haze0 = Mth.clamp(aerialHaze * (1.12F - t0 * 0.15F), 0.0F, 0.84F);
            float haze1 = Mth.clamp(aerialHaze * (1.12F - t1 * 0.15F), 0.0F, 0.84F);

            float v0 = t0 * 2.6F + vScroll;
            float v1 = t1 * 2.6F + vScroll;

            for (int seg = 0; seg < segments; seg++) {
                float u0 = (float) seg / (float) segments;
                float u1 = (float) (seg + 1) / (float) segments;

                float sa0 = u0 * Mth.TWO_PI + spin;
                float sa1 = u1 * Mth.TWO_PI + spin;
                float c0 = Mth.cos(sa0), s0 = Mth.sin(sa0);
                float c1 = Mth.cos(sa1), s1 = Mth.sin(sa1);

                float sh0 = cloudShade(c0, 0.15F, s0);
                float sh1 = cloudShade(c1, 0.15F, s1);

                float r0a = Mth.lerp(haze0, r * sh0, fogR);
                float g0a = Mth.lerp(haze0, g * sh0, fogG);
                float b0a = Mth.lerp(haze0, b * sh0, fogB);

                float r1a = Mth.lerp(haze0, r * sh1, fogR);
                float g1a = Mth.lerp(haze0, g * sh1, fogG);
                float b1a = Mth.lerp(haze0, b * sh1, fogB);

                float r0b = Mth.lerp(haze1, r * sh0, fogR);
                float g0b = Mth.lerp(haze1, g * sh0, fogG);
                float b0b = Mth.lerp(haze1, b * sh0, fogB);

                float r1b = Mth.lerp(haze1, r * sh1, fogR);
                float g1b = Mth.lerp(haze1, g * sh1, fogG);
                float b1b = Mth.lerp(haze1, b * sh1, fogB);

                // TRUE OUTWARD CCW winding
                addBlockVertex(consumer, mat, normalMat, cx0 + c0 * rad0, y0, cz0 + s0 * rad0, r0a, g0a, b0a, a0, u0, v0, c0, 0.15F, s0);
                addBlockVertex(consumer, mat, normalMat, cx1 + c0 * rad1, y1, cz1 + s0 * rad1, r0b, g0b, b0b, a1, u0, v1, c0, 0.15F, s0);
                addBlockVertex(consumer, mat, normalMat, cx1 + c1 * rad1, y1, cz1 + s1 * rad1, r1b, g1b, b1b, a1, u1, v1, c1, 0.15F, s1);
                addBlockVertex(consumer, mat, normalMat, cx0 + c1 * rad0, y0, cz0 + s1 * rad0, r1a, g1a, b1a, a0, u1, v0, c1, 0.15F, s1);
            }
        }
    }

    private static float cloudShade(float nx, float ny, float nz) {
        float dot = nx * LIGHT_DIR_X + ny * LIGHT_DIR_Y + nz * LIGHT_DIR_Z;
        return Mth.clamp(0.84F + dot * 0.28F, 0.60F, 1.14F);
    }

    /**
     * Smoothly feathers the upper funnel into the wall cloud WITHOUT erasing the emerging funnel
     * during the first seconds of descent (blends layerFrac top-fade into heightT top-fade as touchdown -> 1.0)!
     */
    private static float edgeFade(float layerFrac, float heightT, float touchdown, float baseHorizonFade) {
        float descentTopFade = 1.0F - smoothstep(0.76F, 1.00F, layerFrac);
        float matureTopFade = 1.0F - smoothstep(0.74F, 0.97F, heightT);
        float topFade = Mth.lerp(smoothstep(0.35F, 0.90F, touchdown), descentTopFade, matureTopFade);

        // Soft wispy descending condensation tip while lowering in mid-air
        float tipFade = touchdown < 0.96F
                ? Mth.lerp(touchdown, smoothstep(0.0F, 0.26F, layerFrac), 1.0F)
                : 1.0F;

        float groundFadeRange = Mth.lerp(baseHorizonFade, 0.03F, 0.14F);
        float groundMinAlpha = Mth.lerp(baseHorizonFade, 0.74F, 0.0F);
        float groundFade = Mth.lerp(smoothstep(0.0F, groundFadeRange, layerFrac), groundMinAlpha, 1.0F);

        return topFade * tipFade * groundFade;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Mth.clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    private static void addBlockVertex(VertexConsumer consumer, Matrix4f mat, Matrix3f normalMat,
                                       float x, float y, float z,
                                       float r, float g, float b, float a,
                                       float u, float v,
                                       float nx, float ny, float nz) {
        consumer.vertex(mat, x, y, z)
                .color(Mth.clamp(r, 0.0F, 1.0F), Mth.clamp(g, 0.0F, 1.0F), Mth.clamp(b, 0.0F, 1.0F), Mth.clamp(a, 0.0F, 1.0F))
                .uv(u, v)
                .uv2(LightTexture.FULL_BRIGHT)
                .normal(normalMat, nx, ny, nz)
                .endVertex();
    }

    @Override
    public ResourceLocation getTextureLocation(TornadoEntity entity) {
        return FUNNEL_TEX;
    }
}
