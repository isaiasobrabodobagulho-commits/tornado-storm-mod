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
 * Custom multi-layer volumetric-style 3D Tornado Renderer.
 * Built exclusively with standard RenderType.entityTranslucent quads so it runs smoothly
 * on mobile renderers (GL4ES / MobileGlues / Zink on Helio G99) and desktop OpenGL alike.
 */
public class TornadoRenderer extends EntityRenderer<TornadoEntity> {

    private static final ResourceLocation FUNNEL_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/funnel.png");
    private static final ResourceLocation WALL_CLOUD_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/wall_cloud.png");
    private static final ResourceLocation DEBRIS_RING_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/debris_ring.png");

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

        // Touchdown animation: funnel extends downward from the wall cloud over first ~3 seconds
        float age = entity.getAgeTicks() + partialTick;
        float touchdown = Mth.clamp(age / 55.0F, 0.05F, 1.0F);
        float totalHeight = scale.height;

        // Subtle lightning illumination tint
        float rBase = Mth.clamp(scale.red + flashBoost * 0.42F, 0.0F, 1.0F);
        float gBase = Mth.clamp(scale.green + flashBoost * 0.46F, 0.0F, 1.0F);
        float bBase = Mth.clamp(scale.blue + flashBoost * 0.58F, 0.0F, 1.0F);

        poseStack.pushPose();

        // 1. Inner dark vortex core (fast spin, creates depth inside the funnel)
        VertexConsumer funnelConsumer = bufferSource.getBuffer(RenderType.entityTranslucent(FUNNEL_TEX));
        renderFunnelMesh(
                poseStack, funnelConsumer, scale, segments, layers,
                time, totalHeight, touchdown, strength,
                0.70F, 0.068F + scale.level * 0.014F, 0.028F,
                rBase * 0.72F, gBase * 0.74F, bBase * 0.78F, scale.alpha * 0.88F * strength,
                renderLight, 0.0F
        );

        // 2. Outer condensation cloud sheath (slightly wider, counter-phase texture scroll for volumetric look)
        renderFunnelMesh(
                poseStack, funnelConsumer, scale, segments, layers,
                time, totalHeight, touchdown, strength,
                1.06F, 0.045F + scale.level * 0.011F, 0.019F,
                rBase, gBase, bBase, scale.alpha * 0.58F * strength,
                renderLight, 0.37F
        );

        // 3. Swirling ground debris collar / dust skirt (visible once funnel touches near the ground)
        if (touchdown > 0.55F) {
            float debrisStrength = Mth.clamp((touchdown - 0.55F) / 0.45F, 0.0F, 1.0F) * strength;
            VertexConsumer debrisConsumer = bufferSource.getBuffer(RenderType.entityTranslucent(DEBRIS_RING_TEX));
            renderDebrisCollar(
                    poseStack, debrisConsumer, scale, segments,
                    time, debrisStrength,
                    Mth.clamp(scale.debrisRed + flashBoost * 0.25F, 0.0F, 1.0F),
                    Mth.clamp(scale.debrisGreen + flashBoost * 0.25F, 0.0F, 1.0F),
                    Mth.clamp(scale.debrisBlue + flashBoost * 0.30F, 0.0F, 1.0F),
                    scale.debrisAlpha * debrisStrength,
                    renderLight
            );
        }

        // 4. Overhead rotating Wall Cloud / Mesocyclone (3 layered storm cloud discs)
        VertexConsumer wallConsumer = bufferSource.getBuffer(RenderType.entityTranslucent(WALL_CLOUD_TEX));
        renderWallCloud(
                poseStack, wallConsumer, scale, time, totalHeight, strength,
                rBase * 0.76F, gBase * 0.78F, bBase * 0.86F,
                renderLight
        );

        poseStack.popPose();
    }

    private void renderFunnelMesh(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                  int segments, int layers, float time, float totalHeight,
                                  float touchdown, float strength,
                                  float radiusMult, float spinSpeed, float climbSpeed,
                                  float r, float g, float b, float baseAlpha,
                                  int light, float uvPhase) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float spinAngle = time * spinSpeed;
        float vScroll = -time * climbSpeed + uvPhase;

        // Visible start normalized height: during touchdown, funnel descends from 1.0 down to 0.0
        float minT = 1.0F - touchdown;

        for (int ly = 0; ly < layers; ly++) {
            float f0 = (float) ly / (float) layers;
            float f1 = (float) (ly + 1) / (float) layers;

            float t0 = Mth.lerp(f0, minT, 1.0F);
            float t1 = Mth.lerp(f1, minT, 1.0F);

            float y0 = t0 * totalHeight;
            float y1 = t1 * totalHeight;

            // Slight organic pulsing radius along the funnel
            float pulse0 = 1.0F + 0.07F * Mth.sin(t0 * 11.0F - time * 0.14F);
            float pulse1 = 1.0F + 0.07F * Mth.sin(t1 * 11.0F - time * 0.14F);

            float rad0 = getFunnelRadius(scale, t0) * radiusMult * pulse0 * (0.45F + 0.55F * strength);
            float rad1 = getFunnelRadius(scale, t1) * radiusMult * pulse1 * (0.45F + 0.55F * strength);

            // Organic S-curve sway (zero at ground and top cloud attachment)
            float swayEnv0 = Mth.sin(t0 * Mth.PI);
            float swayEnv1 = Mth.sin(t1 * Mth.PI);

            float offX0 = swayEnv0 * scale.swayAmplitude * Mth.sin(t0 * 4.2F - time * 0.055F);
            float offZ0 = swayEnv0 * scale.swayAmplitude * Mth.cos(t0 * 3.5F - time * 0.043F);
            float offX1 = swayEnv1 * scale.swayAmplitude * Mth.sin(t1 * 4.2F - time * 0.055F);
            float offZ1 = swayEnv1 * scale.swayAmplitude * Mth.cos(t1 * 3.5F - time * 0.043F);

            // Smooth alpha fade at the very tip (bottom during formation) and very top seam into wall cloud
            float a0 = baseAlpha * edgeFade(f0, t0);
            float a1 = baseAlpha * edgeFade(f1, t1);

            // Subtle darker tint near the upper storm cloud, slightly dusty lighter tint near bottom
            float shade0 = 0.88F + 0.16F * (1.0F - t0);
            float shade1 = 0.88F + 0.16F * (1.0F - t1);

            float r0 = Mth.clamp(r * shade0, 0.0F, 1.0F);
            float g0 = Mth.clamp(g * shade0, 0.0F, 1.0F);
            float b0 = Mth.clamp(b * shade0, 0.0F, 1.0F);

            float r1 = Mth.clamp(r * shade1, 0.0F, 1.0F);
            float g1 = Mth.clamp(g * shade1, 0.0F, 1.0F);
            float b1 = Mth.clamp(b * shade1, 0.0F, 1.0F);

            float v0 = t0 * 2.4F + vScroll;
            float v1 = t1 * 2.4F + vScroll;

            // Twist angle increases with height for helical cloud banding
            float twist0 = spinAngle + t0 * 1.4F;
            float twist1 = spinAngle + t1 * 1.4F;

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

                float x00 = offX0 + c0a * rad0;
                float z00 = offZ0 + s0a * rad0;
                float x10 = offX0 + c1a * rad0;
                float z10 = offZ0 + s1a * rad0;

                float x11 = offX1 + c1b * rad1;
                float z11 = offZ1 + s1b * rad1;
                float x01 = offX1 + c0b * rad1;
                float z01 = offZ1 + s0b * rad1;

                // Quad vertices (CCW facing outward)
                addVertex(consumer, mat, normalMat, x00, y0, z00, r0, g0, b0, a0, u0 * 2.0F, v0, c0a, 0.15F, s0a, light);
                addVertex(consumer, mat, normalMat, x10, y0, z10, r0, g0, b0, a0, u1 * 2.0F, v0, c1a, 0.15F, s1a, light);
                addVertex(consumer, mat, normalMat, x11, y1, z11, r1, g1, b1, a1, u1 * 2.0F, v1, c1b, 0.15F, s1b, light);
                addVertex(consumer, mat, normalMat, x01, y1, z01, r1, g1, b1, a1, u0 * 2.0F, v1, c0b, 0.15F, s0b, light);
            }
        }
    }

    private void renderDebrisCollar(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                    int segments, float time, float debrisStrength,
                                    float r, float g, float b, float alpha, int light) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float collarHeight = 3.2F + scale.level * 2.1F;
        float bottomRad = scale.baseRadius * 1.45F * debrisStrength;
        float midRad = scale.baseRadius * 2.15F * debrisStrength;
        float topRad = scale.baseRadius * 1.65F * debrisStrength;

        float[] ys = {0.1F, collarHeight * 0.45F, collarHeight};
        float[] rads = {bottomRad, midRad, topRad};
        float[] alphas = {alpha * 0.85F, alpha, alpha * 0.08F};
        float[] vs = {0.05F, 0.50F, 0.96F};

        float spin = time * (0.095F + scale.level * 0.018F);

        for (int band = 0; band < 2; band++) {
            float y0 = ys[band];
            float y1 = ys[band + 1];
            float rad0 = rads[band];
            float rad1 = rads[band + 1];
            float a0 = alphas[band];
            float a1 = alphas[band + 1];
            float v0 = vs[band];
            float v1 = vs[band + 1];

            for (int seg = 0; seg < segments; seg++) {
                float u0 = (float) seg / (float) segments;
                float u1 = (float) (seg + 1) / (float) segments;

                float ang0 = u0 * Mth.TWO_PI + spin;
                float ang1 = u1 * Mth.TWO_PI + spin;

                float c0 = Mth.cos(ang0), s0 = Mth.sin(ang0);
                float c1 = Mth.cos(ang1), s1 = Mth.sin(ang1);

                addVertex(consumer, mat, normalMat, c0 * rad0, y0, s0 * rad0, r, g, b, a0, u0 * 2.0F, v0, c0, 0.25F, s0, light);
                addVertex(consumer, mat, normalMat, c1 * rad0, y0, s1 * rad0, r, g, b, a0, u1 * 2.0F, v0, c1, 0.25F, s1, light);
                addVertex(consumer, mat, normalMat, c1 * rad1, y1, s1 * rad1, r, g, b, a1, u1 * 2.0F, v1, c1, 0.25F, s1, light);
                addVertex(consumer, mat, normalMat, c0 * rad1, y1, s0 * rad1, r, g, b, a1, u0 * 2.0F, v1, c0, 0.25F, s0, light);
            }
        }
    }

    private void renderWallCloud(PoseStack poseStack, VertexConsumer consumer, TornadoScale scale,
                                 float time, float totalHeight, float strength,
                                 float r, float g, float b, int light) {
        // 3 stacked horizontal rotating cloud discs forming a thick supercell mesocyclone overhead
        float[] heights = {totalHeight - 1.2F, totalHeight + 1.8F, totalHeight + 5.0F};
        float[] scales = {0.72F, 1.0F, 1.22F};
        float[] alphas = {0.78F, 0.88F, 0.62F};
        float[] speeds = {0.018F, 0.012F, -0.008F};

        for (int i = 0; i < 3; i++) {
            float radius = scale.wallCloudRadius * scales[i] * (0.4F + 0.6F * strength);
            float y = heights[i];
            float rot = time * speeds[i] * (1.0F + scale.level * 0.15F);
            float a = alphas[i] * strength;
            float shade = 0.82F + i * 0.10F;

            poseStack.pushPose();
            poseStack.translate(0.0, y, 0.0);

            PoseStack.Pose pose = poseStack.last();
            Matrix4f mat = pose.pose();
            Matrix3f normalMat = pose.normal();

            float cos = Mth.cos(rot);
            float sin = Mth.sin(rot);

            // 4 rotated corners of the cloud billboard disc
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

    private static float getFunnelRadius(TornadoScale scale, float t) {
        float curve = (float) Math.pow(Mth.clamp(t, 0.0F, 1.0F), 1.65);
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
                .color(r, g, b, a)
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
