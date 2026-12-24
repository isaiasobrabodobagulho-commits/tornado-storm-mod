package com.tornadostorm.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.tornado.TornadoScale;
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
 * Tornado Storm v4.1 Unified Funnel Geometry Renderer.
 *
 * EntityRenderer.render() is intentionally a no-op: ALL tornadoes (near and far, 0..580 blocks)
 * are rendered in a single unified, depth-ordered pipeline inside TornadoSkyRenderer
 * (Back Clouds -> Culled Funnel -> Front Wall Cloud / Condensation Collar / Ground Dust Cloud -> Lightning).
 * This completely eliminates funnel duplication, phase desync, depth-fighting rips, and cloud cutouts.
 */
public class TornadoRenderer extends EntityRenderer<TornadoEntity> {

    public static final ResourceLocation FUNNEL_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/funnel.png");

    // Consistent directional storm lighting vector (evaluated purely on CPU, zero double-lighting)
    private static final float LIGHT_DIR_X = 0.56F;
    private static final float LIGHT_DIR_Y = 0.54F;
    private static final float LIGHT_DIR_Z = 0.62F;

    public TornadoRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
    }

    @Override
    public boolean shouldRender(TornadoEntity entity, Frustum frustum, double camX, double camY, double camZ) {
        // Rendered exclusively through TornadoSkyRenderer's unified pipeline
        return false;
    }

    @Override
    public void render(TornadoEntity entity, float entityYaw, float partialTick,
                       PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        // Intentional no-op: unified rendering happens in TornadoSkyRenderer
    }

    /**
     * Smooth 0..1 touchdown progress for graceful descent from the wall cloud to the ground.
     */
    public static float computeTouchdown(float age) {
        float t = Mth.clamp(age / 58.0F, 0.0F, 1.0F);
        float smooth = t * t * (3.0F - 2.0F * t);
        return Mth.lerp(smooth, 0.08F, 1.0F);
    }

    /**
     * Sway centerline offset X at normalized height t in [0, 1].
     * Shared with TornadoSkyRenderer so condensation puffs hug the funnel accurately.
     */
    public static float getFunnelOffsetX(TornadoScale scale, float t, float animTime) {
        float swayEnv = Mth.sin(t * Mth.PI);
        return swayEnv * scale.swayAmplitude * Mth.sin(t * 4.2F - animTime * 0.048F);
    }

    /**
     * Sway centerline offset Z at normalized height t in [0, 1].
     */
    public static float getFunnelOffsetZ(TornadoScale scale, float t, float animTime) {
        float swayEnv = Mth.sin(t * Mth.PI);
        return swayEnv * scale.swayAmplitude * Mth.cos(t * 3.5F - animTime * 0.039F);
    }

    /**
     * Renders the unified multi-layer swirling funnel with true outward CCW winding,
     * backface culling (CULL), COLOR_WRITE (no depth-buffer cutouts), smooth fade into the
     * wall cloud collar, and progressive aerial perspective haze.
     */
    public static void renderUnifiedFunnel(PoseStack poseStack, MultiBufferSource bufferSource,
                                           TornadoScale scale, float age, float animTime,
                                           float strength, float flashBoost,
                                           float fogR, float fogG, float fogB,
                                           float aerialHaze, float baseHorizonFade,
                                           boolean distantLod) {
        if (strength <= 0.02F) {
            return;
        }

        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int segments = distantLod ? Math.max(12, quality.radialSegments - 6) : quality.radialSegments;
        int layers = distantLod ? Math.max(10, quality.verticalLayers - 6) : quality.verticalLayers;

        float spinMult = 0.68F + scale.level * 0.36F + (scale.level >= 4 ? (scale.level - 3) * 0.32F : 0.0F);
        float touchdown = computeTouchdown(age);
        float totalHeight = scale.height;

        // Smooth formation opacity ramp (avoids sudden darkening snap upon ground contact)
        float formAlpha = 0.58F + 0.42F * touchdown;
        float effStrength = strength * formAlpha;

        // Natural brooding storm tones — rich contrast so fibrous condensation bands remain readable
        float rBase = Mth.clamp(scale.red + flashBoost * 0.24F, 0.14F, 0.98F);
        float gBase = Mth.clamp(scale.green + flashBoost * 0.28F, 0.16F, 0.98F);
        float bBase = Mth.clamp(scale.blue + flashBoost * 0.36F, 0.20F, 1.00F);

        VertexConsumer funnelConsumer = bufferSource.getBuffer(ModRenderTypes.volumetricFunnelCulled(FUNNEL_TEX));

        poseStack.pushPose();

        // 1a. Dense inner vortex core (backface-culled outward CCW, COLOR_WRITE -> zero rips/flicker)
        renderFunnelLayer(
                poseStack, funnelConsumer, scale, segments, layers,
                animTime, totalHeight, touchdown, strength,
                0.72F, 0.064F * spinMult, 0.026F * spinMult,
                rBase * 0.72F, gBase * 0.75F, bBase * 0.80F,
                Math.min(0.95F, scale.alpha * 0.92F * effStrength),
                fogR, fogG, fogB, aerialHaze, baseHorizonFade, 0.0F
        );

        // 1b. Main sculpted turbulent condensation funnel body
        renderFunnelLayer(
                poseStack, funnelConsumer, scale, segments, layers,
                animTime, totalHeight, touchdown, strength,
                1.00F, 0.044F * spinMult, 0.019F * spinMult,
                rBase * 0.96F, gBase * 0.98F, bBase * 1.02F,
                scale.alpha * 0.68F * effStrength,
                fogR, fogG, fogB, aerialHaze, baseHorizonFade, 0.37F
        );

        // 1c. Soft outer misty condensation sheath (breaks hard cylinder silhouette edge)
        if (!distantLod || scale.level >= 3) {
            renderFunnelLayer(
                    poseStack, funnelConsumer, scale, segments, Math.max(8, layers - 4),
                    animTime, totalHeight * 0.96F, touchdown, strength,
                    1.20F, 0.078F * spinMult, 0.032F * spinMult,
                    Math.min(1.0F, rBase * 1.14F), Math.min(1.0F, gBase * 1.16F), Math.min(1.0F, bBase * 1.20F),
                    0.30F * effStrength,
                    fogR, fogG, fogB, aerialHaze, baseHorizonFade, 0.63F
            );
        }

        // 1d. Multi-vortex orbiting satellite sub-funnels on violent tornadoes (EF3-EF5)
        if (!distantLod && scale.level >= 3 && quality != TornadoPerformance.Quality.LOW && touchdown > 0.68F) {
            int subCount = scale.level >= 5 ? 3 : 2;
            float subStrength = smoothstep(0.68F, 1.0F, touchdown) * strength;
            int subSegs = Math.max(10, segments / 2);
            int subLayers = Math.max(8, layers / 2);

            for (int i = 0; i < subCount; i++) {
                float orbitAng = animTime * (0.042F * spinMult) + i * (Mth.TWO_PI / subCount);
                float orbitDist = scale.baseRadius * (0.86F + 0.16F * Mth.sin(animTime * 0.055F + i * 2.1F));
                float subHeight = totalHeight * (0.46F + (i % 2) * 0.12F);
                renderSubVortex(
                        poseStack, funnelConsumer, scale, subSegs, subLayers,
                        animTime, subHeight, subStrength, orbitAng, orbitDist, spinMult,
                        rBase * 0.88F, gBase * 0.90F, bBase * 0.95F,
                        scale.alpha * 0.56F * subStrength,
                        fogR, fogG, fogB, aerialHaze, baseHorizonFade, i * 1.9F
                );
            }
        }

        poseStack.popPose();
    }

    private static void renderFunnelLayer(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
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
        float widthScale = 0.52F + 0.48F * strength;

        for (int ly = 0; ly < layers; ly++) {
            float f0 = (float) ly / (float) layers;
            float f1 = (float) (ly + 1) / (float) layers;

            float t0 = Mth.lerp(f0, minT, 1.0F);
            float t1 = Mth.lerp(f1, minT, 1.0F);

            float y0 = t0 * totalHeight;
            float y1 = t1 * totalHeight;

            float pulse0 = 1.0F + 0.065F * Mth.sin(t0 * 13.0F - animTime * 0.14F) + 0.035F * Mth.cos(t0 * 23.0F + animTime * 0.09F);
            float pulse1 = 1.0F + 0.065F * Mth.sin(t1 * 13.0F - animTime * 0.14F) + 0.035F * Mth.cos(t1 * 23.0F + animTime * 0.09F);

            // Narrow descending condensation tip while still forming in mid-air
            float tipTaper0 = touchdown < 0.98F ? Mth.lerp(smoothstep(0.0F, 0.22F, f0), 0.35F + 0.65F * touchdown, 1.0F) : 1.0F;
            float tipTaper1 = touchdown < 0.98F ? Mth.lerp(smoothstep(0.0F, 0.22F, f1), 0.35F + 0.65F * touchdown, 1.0F) : 1.0F;

            float rad0 = scale.getFunnelRadiusAt(t0) * radiusMult * pulse0 * widthScale * tipTaper0;
            float rad1 = scale.getFunnelRadiusAt(t1) * radiusMult * pulse1 * widthScale * tipTaper1;

            float offX0 = getFunnelOffsetX(scale, t0, animTime);
            float offZ0 = getFunnelOffsetZ(scale, t0, animTime);
            float offX1 = getFunnelOffsetX(scale, t1, animTime);
            float offZ1 = getFunnelOffsetZ(scale, t1, animTime);

            float a0 = baseAlpha * edgeFade(f0, t0, touchdown, baseHorizonFade);
            float a1 = baseAlpha * edgeFade(f1, t1, touchdown, baseHorizonFade);
            if (a0 <= 0.004F && a1 <= 0.004F) {
                continue;
            }

            // Darker near brooding wall cloud & ground, slightly luminous mid-vortex for 3D depth
            float vGrad0 = 0.78F + 0.22F * Mth.sin(t0 * Mth.PI * 0.85F);
            float vGrad1 = 0.78F + 0.22F * Mth.sin(t1 * Mth.PI * 0.85F);

            // Aerial perspective haze is slightly thicker near the ground horizon
            float haze0 = Mth.clamp(aerialHaze * (1.14F - t0 * 0.22F), 0.0F, 0.84F);
            float haze1 = Mth.clamp(aerialHaze * (1.14F - t1 * 0.22F), 0.0F, 0.84F);

            float v0 = t0 * 2.5F + vScroll;
            float v1 = t1 * 2.5F + vScroll;

            float twist0 = spinAngle + t0 * 2.2F;
            float twist1 = spinAngle + t1 * 2.2F;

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

                float bump0a = 1.0F + 0.055F * Mth.sin(u0 * Mth.TWO_PI * 3.0F + t0 * 7.5F);
                float bump1a = 1.0F + 0.055F * Mth.sin(u1 * Mth.TWO_PI * 3.0F + t0 * 7.5F);
                float bump0b = 1.0F + 0.055F * Mth.sin(u0 * Mth.TWO_PI * 3.0F + t1 * 7.5F);
                float bump1b = 1.0F + 0.055F * Mth.sin(u1 * Mth.TWO_PI * 3.0F + t1 * 7.5F);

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

    private static void renderSubVortex(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                        int segments, int layers, float animTime, float subHeight,
                                        float strength, float orbitAng, float orbitDist, float spinMult,
                                        float r, float g, float b, float baseAlpha,
                                        float fogR, float fogG, float fogB,
                                        float aerialHaze, float baseHorizonFade, float phase) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float spin = animTime * 0.095F * spinMult + phase;
        float vScroll = -animTime * 0.032F * spinMult + phase;
        float baseRad = Math.max(0.50F, scale.baseRadius * 0.22F);
        float topRad = baseRad * 2.4F;

        for (int ly = 0; ly < layers; ly++) {
            float t0 = (float) ly / (float) layers;
            float t1 = (float) (ly + 1) / (float) layers;

            float y0 = t0 * subHeight;
            float y1 = t1 * subHeight;

            float ang0 = orbitAng + t0 * 1.45F;
            float ang1 = orbitAng + t1 * 1.45F;
            float dist0 = orbitDist * (1.0F - t0 * 0.45F) + Mth.sin(t0 * 5.0F + animTime * 0.075F + phase) * 0.75F;
            float dist1 = orbitDist * (1.0F - t1 * 0.45F) + Mth.sin(t1 * 5.0F + animTime * 0.075F + phase) * 0.75F;

            float cx0 = Mth.cos(ang0) * dist0;
            float cz0 = Mth.sin(ang0) * dist0;
            float cx1 = Mth.cos(ang1) * dist1;
            float cz1 = Mth.sin(ang1) * dist1;

            float rad0 = Mth.lerp(t0 * t0, baseRad, topRad) * strength;
            float rad1 = Mth.lerp(t1 * t1, baseRad, topRad) * strength;

            float bFade0 = Mth.lerp(baseHorizonFade, 1.0F, smoothstep(0.0F, 0.22F, t0));
            float bFade1 = Mth.lerp(baseHorizonFade, 1.0F, smoothstep(0.0F, 0.22F, t1));
            float a0 = baseAlpha * Mth.sin(t0 * Mth.PI) * bFade0;
            float a1 = baseAlpha * Mth.sin(t1 * Mth.PI) * bFade1;

            float haze0 = Mth.clamp(aerialHaze * (1.12F - t0 * 0.15F), 0.0F, 0.84F);
            float haze1 = Mth.clamp(aerialHaze * (1.12F - t1 * 0.15F), 0.0F, 0.84F);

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
     * Smoothly fades the top of the funnel to ZERO alpha inside the overhanging wall cloud,
     * gently softens the descending tip during formation, and dissolves the base softly into
     * horizon mist when beyond loaded terrain distance.
     */
    private static float edgeFade(float layerFrac, float heightT, float touchdown, float baseHorizonFade) {
        // Top fades completely to 0.0 inside the wall cloud (t = 0.72 -> 0.96)
        float topFade = 1.0F - smoothstep(0.72F, 0.96F, heightT);

        // Soft descending tip during formation (touchdown < 1.0)
        float tipFade = touchdown < 0.98F
                ? Mth.lerp(touchdown, smoothstep(0.0F, 0.22F, layerFrac), 1.0F)
                : 1.0F;

        // Ground contact fade: subtle when near, stronger mist blend when far beyond loaded terrain
        float groundFadeRange = Mth.lerp(baseHorizonFade, 0.03F, 0.14F);
        float groundMinAlpha = Mth.lerp(baseHorizonFade, 0.72F, 0.0F);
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
