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
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Tornado Storm v4.1 Unified Volumetric Sky & Tornado Renderer.
 *
 * Key architectural upgrades:
 * - Single unified pipeline for ALL tornadoes (0..580 blocks) using one deterministic clock
 *   (age + entityId phase), eliminating duplicate funnels, phase desync, and transition pops.
 * - 2x2 texture atlas (3 distinct asymmetric cumulus clouds + 1 churning ground dust puff)
 *   with per-puff random roll angle & horizontal flip in ONE draw call per pass.
 * - Per-tornado 3-pass depth ordering (Back Clouds/Dust -> Backface-Culled Funnel -> Front Wall Cloud/
 *   Condensation Veil/Ground Dust -> Continuous Branching Additive Lightning) with COLOR_WRITE.
 * - Progressive aerial perspective haze & horizon mist grounding so distant tornadoes dissolve
 *   naturally into the foggy horizon without floating cutouts.
 * - Zero-allocation precomputed seed tables, reusable puff/bolt pools, frustum culling,
 *   underground skip, Overworld sky check, and strict try/finally RenderType-targeted batch flushing.
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoSkyRenderer {

    private static final ResourceLocation CLOUDS_ATLAS_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/clouds_atlas.png");

    private static final double MAX_LONG_RANGE_DIST = 580.0;

    // 2x2 atlas UV quadrants with safe 4px transparent inset (zero bilinear bleed)
    private static final float[] ATLAS_U0 = {0.008F, 0.508F, 0.008F, 0.508F};
    private static final float[] ATLAS_U1 = {0.492F, 0.992F, 0.492F, 0.992F};
    private static final float[] ATLAS_V0 = {0.008F, 0.008F, 0.508F, 0.508F};
    private static final float[] ATLAS_V1 = {0.492F, 0.492F, 0.992F, 0.992F};
    private static final int QUAD_DUST = 3;

    // Precomputed deterministic RNG tables (ZERO Math.sin seed hashes per frame!)
    private static final int SEED_COUNT = 1024;
    private static final float[] SEED_A = new float[SEED_COUNT];
    private static final float[] SEED_B = new float[SEED_COUNT];
    private static final float[] SEED_C = new float[SEED_COUNT];
    private static final float[] SEED_D = new float[SEED_COUNT];

    // Supercell radii per EF scale (calibrated to fit cleanly within far clip without overdraw)
    private static final float[] SUPERCELL_RADII = {30.0F, 48.0F, 76.0F, 110.0F, 148.0F, 185.0F};

    // Supercell tier templates (static -> zero per-frame array allocations)
    private static final float[] TIER_R_MIN  = {0.04F, 0.18F, 0.38F, 0.62F, 0.14F};
    private static final float[] TIER_R_MAX  = {0.25F, 0.48F, 0.72F, 1.00F, 0.70F};
    private static final float[] TIER_Y_LOW  = {-11.0F, -2.5F,  6.5F, 14.0F, 22.0F};
    private static final float[] TIER_Y_HIGH = {  1.5F,  7.5F, 16.5F, 25.0F, 44.0F};
    private static final float[] TIER_SPIN   = { 2.10F,  1.35F, 0.88F, 0.50F, 0.36F};
    private static final float[] TIER_SHADE  = { 0.62F,  0.74F, 0.96F, 0.80F, 1.22F};
    private static final float[] TIER_SIZE   = { 0.82F,  1.02F, 1.18F, 1.32F, 1.38F};
    private static final int[]   TIER_COUNTS = { 16,     24,    30,    34,    24   };

    // Ambient sky cloud cluster offsets (horizontal irregular cumulus banks — NOT vertical pancake stacks!)
    private static final float[] SKY_OX = {  0.00F, -0.78F,  0.74F, -0.34F,  0.38F,  0.08F };
    private static final float[] SKY_OY = {  0.04F, -0.04F, -0.03F,  0.18F,  0.14F,  0.26F };
    private static final float[] SKY_OZ = {  0.00F,  0.28F, -0.26F, -0.38F,  0.34F, -0.08F };
    private static final float[] SKY_OS = {  1.00F,  0.78F,  0.76F,  0.68F,  0.66F,  0.58F };
    private static final float[] SKY_SH = {  0.94F,  0.88F,  0.90F,  1.02F,  1.00F,  1.06F };

    static {
        Random rng = new Random(420691337L);
        for (int i = 0; i < SEED_COUNT; i++) {
            SEED_A[i] = rng.nextFloat();
            SEED_B[i] = rng.nextFloat();
            SEED_C[i] = rng.nextFloat();
            SEED_D[i] = rng.nextFloat();
        }
    }

    /** Mutable pooled billboard puff to eliminate per-frame heap allocations. */
    private static final class CloudPuff {
        float x, y, z;
        float halfW, halfH;
        float rollCos, rollSin;
        float r, g, b, a;
        double distSq;
        int quadIdx;
        boolean flipU;

        void set(float x, float y, float z, float halfW, float halfH,
                 float rollAngle, float r, float g, float b, float a,
                 double distSq, int quadIdx, boolean flipU) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.halfW = halfW;
            this.halfH = halfH;
            this.rollCos = Mth.cos(rollAngle);
            this.rollSin = Mth.sin(rollAngle);
            this.r = r;
            this.g = g;
            this.b = b;
            this.a = a;
            this.distSq = distSq;
            this.quadIdx = quadIdx;
            this.flipU = flipU;
        }
    }

    /** Reusable pool of CloudPuff instances. */
    private static final class PuffPool {
        private final List<CloudPuff> storage = new ArrayList<>(512);
        private int used = 0;

        void reset() {
            used = 0;
        }

        CloudPuff obtain() {
            if (used < storage.size()) {
                return storage.get(used++);
            }
            CloudPuff p = new CloudPuff();
            storage.add(p);
            used++;
            return p;
        }
    }

    /** Per-frame tornado render descriptor (reusable to avoid allocations). */
    private static final class RenderTornado {
        int entityId;
        double worldX, worldY, worldZ;
        double relX, relY, relZ;
        double dist3D;
        TornadoScale scale;
        float age;
        float animTime;
        float strength;
        float flashBoost;
        boolean localPresent;
    }

    /** Precomputed continuous branching lightning bolt polyline for localized cloud glow & rendering. */
    private static final class BoltPolyline {
        static final int MAX_MAIN = 12;
        static final int MAX_BRANCHES = 3;
        static final int MAX_BRANCH_PTS = 5;

        int mainCount;
        final float[] mx = new float[MAX_MAIN];
        final float[] my = new float[MAX_MAIN];
        final float[] mz = new float[MAX_MAIN];

        int branchCount;
        final int[] branchLen = new int[MAX_BRANCHES];
        final float[][] bx = new float[MAX_BRANCHES][MAX_BRANCH_PTS];
        final float[][] by = new float[MAX_BRANCHES][MAX_BRANCH_PTS];
        final float[][] bz = new float[MAX_BRANCHES][MAX_BRANCH_PTS];

        float glowCenterX, glowCenterY, glowCenterZ;
        float intensity;
    }

    private static final PuffPool SKY_POOL = new PuffPool();
    private static final PuffPool STORM_POOL = new PuffPool();
    private static final List<CloudPuff> SKY_PUFFS = new ArrayList<>(256);
    private static final List<CloudPuff> BACK_PUFFS = new ArrayList<>(256);
    private static final List<CloudPuff> FRONT_PUFFS = new ArrayList<>(256);
    private static final List<RenderTornado> RENDER_TORNADOES = new ArrayList<>(16);
    private static final Set<Integer> SEEN_IDS = new HashSet<>(16);
    private static final BoltPolyline[] ACTIVE_BOLTS = {new BoltPolyline(), new BoltPolyline()};

    private static final Comparator<CloudPuff> BACK_TO_FRONT =
            (a, b) -> Double.compare(b.distSq, a.distSq);
    private static final Comparator<RenderTornado> FARTHEST_FIRST =
            (a, b) -> Double.compare(b.dist3D, a.dist3D);

    private TornadoSkyRenderer() {}

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            return;
        }

        RenderLevelStageEvent.Stage stage = event.getStage();
        if (stage != RenderLevelStageEvent.Stage.AFTER_SKY
                && stage != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }

        Camera camera = event.getCamera();
        Vec3 camPos = camera.getPosition();
        BlockPos camBlock = camera.getBlockPosition();
        boolean isUnderground = camPos.y < (level.getSeaLevel() - 10)
                && level.getBrightness(LightLayer.SKY, camBlock) == 0;
        boolean hasNormalSky = level.effects().skyType() == DimensionSpecialEffects.SkyType.NORMAL;

        PoseStack poseStack = event.getPoseStack();
        float partialTick = event.getPartialTick();
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
        Frustum frustum = event.getFrustum();

        float[] fogCol = RenderSystem.getShaderFogColor();
        float fogR = fogCol != null && fogCol.length >= 3 ? fogCol[0] : 0.65F;
        float fogG = fogCol != null && fogCol.length >= 3 ? fogCol[1] : 0.75F;
        float fogB = fogCol != null && fogCol.length >= 3 ? fogCol[2] : 0.90F;

        // === STAGE 1: Seamless Storm Sky Gradient Dome + Natural Multi-Puff Cumulus Sky Clouds ===
        if (stage == RenderLevelStageEvent.Stage.AFTER_SKY) {
            if (!hasNormalSky || isUnderground) {
                return;
            }

            float stormIntensity = TornadoAtmosphereEvents.getStormIntensity();
            float flashIntensity = TornadoAtmosphereEvents.getFlashIntensity();
            int dominantScale = TornadoAtmosphereEvents.getDominantScale();
            float skyClock = (float) ((level.getGameTime() % 240000L) + partialTick);

            float prevFogStart = RenderSystem.getShaderFogStart();
            float prevFogEnd = RenderSystem.getShaderFogEnd();
            try {
                RenderSystem.setShaderFogStart(900.0F);
                RenderSystem.setShaderFogEnd(1800.0F);

                if (TornadoPerformance.isEffectsEnabled() && (stormIntensity > 0.01F || flashIntensity > 0.01F)) {
                    renderStormSkyOvercast(poseStack, bufferSource, stormIntensity, flashIntensity, dominantScale, fogR, fogG, fogB);
                    bufferSource.endBatch(ModRenderTypes.skyDome());
                }

                if (TornadoPerformance.isCustomCloudsEnabled()) {
                    float farClip = Math.max(220.0F, mc.gameRenderer.getDepthFar());
                    renderAmbientSkyClouds(
                            poseStack, bufferSource, camera, frustum, level,
                            skyClock, stormIntensity, flashIntensity, dominantScale,
                            fogR, fogG, fogB, farClip
                    );
                    bufferSource.endBatch(ModRenderTypes.volumetricCloud(CLOUDS_ATLAS_TEX));
                }
            } finally {
                RenderSystem.setShaderFogStart(prevFogStart);
                RenderSystem.setShaderFogEnd(prevFogEnd);
            }
            return;
        }

        // === STAGE 2: Unified Tornadoes (Near + Far), Volumetric Wall Clouds, Ground Dust & Branching Lightning ===
        collectActiveRenderTornadoes(level, camPos, partialTick);
        if (RENDER_TORNADOES.isEmpty()) {
            return;
        }

        RENDER_TORNADOES.sort(FARTHEST_FIRST);

        // Skip distant sky-only storms if deeply underground with no sky exposure
        if (isUnderground && RENDER_TORNADOES.get(RENDER_TORNADOES.size() - 1).dist3D > 48.0) {
            return;
        }

        Vector3f camLeft = camera.getLeftVector();
        Vector3f camUp = camera.getUpVector();
        float rx = -camLeft.x(), ry = -camLeft.y(), rz = -camLeft.z();
        float ux = camUp.x(), uy = camUp.y(), uz = camUp.z();

        float farClip = Math.max(220.0F, mc.gameRenderer.getDepthFar());
        float prevFogStart = RenderSystem.getShaderFogStart();
        float prevFogEnd = RenderSystem.getShaderFogEnd();
        float terrainFogEnd = Math.max(48.0F, prevFogEnd);

        RenderType atlasType = ModRenderTypes.volumetricCloud(CLOUDS_ATLAS_TEX);
        RenderType funnelType = ModRenderTypes.volumetricFunnelCulled(TornadoRenderer.FUNNEL_TEX);
        RenderType lightningType = ModRenderTypes.lightningAdditive();

        try {
            // Push shader fog past farClip because we compute accurate real-distance aerial perspective on CPU
            RenderSystem.setShaderFogStart(farClip * 1.4F);
            RenderSystem.setShaderFogEnd(farClip * 2.8F);

            for (int tIdx = 0; tIdx < RENDER_TORNADOES.size(); tIdx++) {
                RenderTornado rt = RENDER_TORNADOES.get(tIdx);
                TornadoScale scale = rt.scale;
                float supercellMaxR = SUPERCELL_RADII[scale.level];

                // Frustum culling with generous bounds around supercell & height
                double cullR = supercellMaxR + 36.0;
                AABB worldBounds = new AABB(
                        rt.worldX - cullR, rt.worldY - 12.0, rt.worldZ - cullR,
                        rt.worldX + cullR, rt.worldY + scale.height + 64.0, rt.worldZ + cullR
                );
                if (!frustum.isVisible(worldBounds)) {
                    continue;
                }

                float distFade = rt.dist3D > 470.0
                        ? Mth.clamp((float) ((MAX_LONG_RANGE_DIST - rt.dist3D) / 110.0), 0.0F, 1.0F)
                        : 1.0F;
                float strength = rt.strength * distFade;
                if (strength <= 0.02F) {
                    continue;
                }

                // Project distant tornadoes cleanly inside farClip so back of EF4-EF5 supercells NEVER clips!
                float projScale = 1.0F;
                double drawX = rt.relX;
                double drawY = rt.relY;
                double drawZ = rt.relZ;
                float safeTriggerDist = farClip * 0.54F;
                if (rt.dist3D > safeTriggerDist) {
                    float maxCombined = farClip * 0.90F;
                    float neededScale = (float) (maxCombined / (rt.dist3D + supercellMaxR));
                    float distCapScale = (float) ((farClip * 0.68F) / rt.dist3D);
                    projScale = Math.min(1.0F, Math.min(neededScale, distCapScale));
                    drawX *= projScale;
                    drawY *= projScale;
                    drawZ *= projScale;
                }

                // Progressive atmospheric aerial perspective (distant tornadoes soften naturally into horizon fog)
                float hazeStart = Math.min(80.0F, terrainFogEnd * 0.62F);
                float hazeEnd = Math.max(hazeStart + 185.0F, 420.0F);
                float aerialHaze = smoothstep(hazeStart, hazeEnd, (float) rt.dist3D) * 0.72F;

                // Horizon grounding fade when tornado base is beyond visible terrain cutoff
                float baseHorizonFade = smoothstep(terrainFogEnd * 0.70F, terrainFogEnd * 1.15F, (float) rt.dist3D);

                // Intra-cloud sheet lightning pulses on EF3-EF5 (localized to active bolt region!)
                float intraPulse = computeIntraCloudPulse(scale, rt.animTime, rt.entityId);
                float flashBoost = Math.max(rt.flashBoost, intraPulse);

                int activeBoltCount = 0;
                if (scale.level >= 3 && flashBoost > 0.22F) {
                    activeBoltCount = buildIntraCloudBolts(
                            scale, (float) drawX, (float) drawY, (float) drawZ,
                            projScale, rt.animTime, flashBoost, rt.entityId
                    );
                }

                // Horizontal camera-to-tornado axis direction for exact Back vs Front puff splitting
                double horizLen = Math.hypot(drawX, drawZ);
                float axDirX = horizLen > 0.001 ? (float) (drawX / horizLen) : 0.0F;
                float axDirZ = horizLen > 0.001 ? (float) (drawZ / horizLen) : 1.0F;

                STORM_POOL.reset();
                BACK_PUFFS.clear();
                FRONT_PUFFS.clear();

                // 1. Collect sculpted volumetric supercell + wall cloud puffs (with localized bolt glow!)
                collectSupercellPuffs(
                        scale, (float) drawX, (float) drawY, (float) drawZ, projScale,
                        axDirX, axDirZ, rt.animTime, strength,
                        activeBoltCount, fogR, fogG, fogB, aerialHaze
                );

                // 2. Collect organic spiral condensation collar & veil puffs hugging the funnel column
                collectFunnelCondensationPuffs(
                        scale, (float) drawX, (float) drawY, (float) drawZ, projScale,
                        axDirX, axDirZ, rt.age, rt.animTime, strength,
                        flashBoost, fogR, fogG, fogB, aerialHaze, baseHorizonFade
                );

                // 3. Collect churning volumetric ground dust & debris cloud puffs (replaces polygonal bowl!)
                collectGroundDustCloudPuffs(
                        scale, (float) drawX, (float) drawY, (float) drawZ, projScale,
                        axDirX, axDirZ, rt.age, rt.animTime, strength,
                        flashBoost, fogR, fogG, fogB, aerialHaze, baseHorizonFade
                );

                // === PASS A: Back half of wall cloud, supercell, condensation veil & ground dust ===
                if (!BACK_PUFFS.isEmpty()) {
                    BACK_PUFFS.sort(BACK_TO_FRONT);
                    drawPuffList(poseStack, bufferSource, atlasType, BACK_PUFFS, rx, ry, rz, ux, uy, uz);
                    bufferSource.endBatch(atlasType);
                }

                // === PASS B: Unified Backface-Culled Outward-CCW Funnel (zero rips, zero cutouts!) ===
                poseStack.pushPose();
                poseStack.translate(drawX, drawY, drawZ);
                if (projScale < 0.999F) {
                    poseStack.scale(projScale, projScale, projScale);
                }
                TornadoRenderer.renderUnifiedFunnel(
                        poseStack, bufferSource, scale,
                        rt.age, rt.animTime, strength, flashBoost * 0.45F,
                        fogR, fogG, fogB, aerialHaze, baseHorizonFade,
                        rt.dist3D > 135.0
                );
                poseStack.popPose();
                bufferSource.endBatch(funnelType);

                // === PASS C: Front half of wall cloud collar, spiral condensation puffs & ground dust ===
                // Naturally embraces the flaring funnel top and churning base in true 3D!
                if (!FRONT_PUFFS.isEmpty()) {
                    FRONT_PUFFS.sort(BACK_TO_FRONT);
                    drawPuffList(poseStack, bufferSource, atlasType, FRONT_PUFFS, rx, ry, rz, ux, uy, uz);
                    bufferSource.endBatch(atlasType);
                }

                // === PASS D: Continuous, thin, branching camera-facing additive lightning bolts ===
                if (activeBoltCount > 0) {
                    renderActiveBolts(poseStack, bufferSource, lightningType, activeBoltCount, projScale, rx, ry, rz, aerialHaze);
                    bufferSource.endBatch(lightningType);
                }
            }
        } finally {
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
        }
    }

    /**
     * Builds the unified list of all active tornadoes from both ClientTornadoTracker and
     * loaded local TornadoEntity instances, guaranteeing zero duplicates and zero spawn lag.
     */
    private static void collectActiveRenderTornadoes(ClientLevel level, Vec3 camPos, float partialTick) {
        RENDER_TORNADOES.clear();
        SEEN_IDS.clear();

        List<ClientTornadoTracker.TrackedTornado> trackedList = ClientTornadoTracker.getActiveTornadoes();
        for (int i = 0; i < trackedList.size(); i++) {
            ClientTornadoTracker.TrackedTornado tracked = trackedList.get(i);
            Entity localEntity = level.getEntity(tracked.entityId);

            double tx, ty, tz;
            TornadoScale scale;
            float age;
            float strength;
            float flashBoost;
            boolean localPresent;

            if (localEntity instanceof TornadoEntity te && te.isAlive()) {
                tx = Mth.lerp(partialTick, te.xOld, te.getX());
                ty = Mth.lerp(partialTick, te.yOld, te.getY());
                tz = Mth.lerp(partialTick, te.zOld, te.getZ());
                scale = te.getScale();
                age = te.getSmoothAge(partialTick);
                strength = te.getVisualStrength(partialTick);
                flashBoost = te.getFlashTicks() > 0 ? (te.getFlashTicks() / 6.0F) : 0.0F;
                localPresent = true;
            } else {
                tx = tracked.getInterpX(partialTick);
                ty = tracked.getInterpY(partialTick);
                tz = tracked.getInterpZ(partialTick);
                scale = tracked.getScale();
                age = tracked.getInterpAge(partialTick);
                strength = Mth.lerp(partialTick, tracked.prevVisualStrength, tracked.visualStrength);
                flashBoost = tracked.flashTicks > 0 ? (tracked.flashTicks / 6.0F) : 0.0F;
                localPresent = false;
            }

            addRenderTornado(tracked.entityId, tx, ty, tz, camPos, scale, age, strength, flashBoost, localPresent);
            SEEN_IDS.add(tracked.entityId);
        }

        // Also catch newly spawned local TornadoEntities before the first 5-tick sync packet arrives
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof TornadoEntity te && te.isAlive() && !SEEN_IDS.contains(te.getId())) {
                double tx = Mth.lerp(partialTick, te.xOld, te.getX());
                double ty = Mth.lerp(partialTick, te.yOld, te.getY());
                double tz = Mth.lerp(partialTick, te.zOld, te.getZ());
                float age = te.getSmoothAge(partialTick);
                float strength = te.getVisualStrength(partialTick);
                float flashBoost = te.getFlashTicks() > 0 ? (te.getFlashTicks() / 6.0F) : 0.0F;
                addRenderTornado(te.getId(), tx, ty, tz, camPos, te.getScale(), age, strength, flashBoost, true);
            }
        }
    }

    private static void addRenderTornado(int id, double tx, double ty, double tz, Vec3 camPos,
                                         TornadoScale scale, float age, float strength,
                                         float flashBoost, boolean localPresent) {
        if (strength <= 0.02F) {
            return;
        }
        double relX = tx - camPos.x;
        double relY = ty - camPos.y;
        double relZ = tz - camPos.z;
        double dist3D = Math.sqrt(relX * relX + relY * relY + relZ * relZ);
        if (dist3D > MAX_LONG_RANGE_DIST) {
            return;
        }

        RenderTornado rt = new RenderTornado();
        rt.entityId = id;
        rt.worldX = tx;
        rt.worldY = ty;
        rt.worldZ = tz;
        rt.relX = relX;
        rt.relY = relY;
        rt.relZ = relZ;
        rt.dist3D = dist3D;
        rt.scale = scale;
        rt.age = age;
        // Deterministic animation clock based purely on age + entityId (no gameTime float precision loss!)
        rt.animTime = age + ((id * 37) & 511);
        rt.strength = strength;
        rt.flashBoost = flashBoost;
        rt.localPresent = localPresent;
        RENDER_TORNADOES.add(rt);
    }

    /**
     * Generates periodic realistic intra-cloud sheet lightning flickers in EF3-EF5 supercells.
     */
    private static float computeIntraCloudPulse(TornadoScale scale, float animTime, int seed) {
        if (scale.level < 3) return 0.0F;
        float period = scale.level == 5 ? 64.0F : (scale.level == 4 ? 95.0F : 138.0F);
        float phase = ((animTime + (seed & 31) * 17.3F) % period) / period;
        if (phase < 0.042F) {
            return Mth.sin((phase / 0.042F) * Mth.PI) * 0.90F;
        }
        if (phase > 0.062F && phase < 0.098F) {
            return Mth.sin(((phase - 0.062F) / 0.036F) * Mth.PI) * 0.62F;
        }
        return 0.0F;
    }

    /**
     * Builds 1-2 continuous, jagged, branching 3D lightning polylines arcing beneath the supercell.
     * Precomputed BEFORE supercell puff generation so clouds near each bolt receive localized glow!
     */
    private static int buildIntraCloudBolts(TornadoScale scale,
                                            float centerX, float centerY, float centerZ, float projScale,
                                            float animTime, float flashBoost, int entitySeed) {
        int boltCount = scale.level >= 5 ? 2 : 1;
        int boltTick = (int) (animTime / 5.0F);
        float topY = (scale.height - 2.0F) * projScale;
        float boltSpan = (38.0F + scale.level * 15.0F) * projScale;

        for (int b = 0; b < boltCount; b++) {
            BoltPolyline bolt = ACTIVE_BOLTS[b];
            int sBase = Math.abs(boltTick * 37 + b * 97 + entitySeed * 19) & 1023;

            float startAng = SEED_A[sBase] * Mth.TWO_PI;
            float startR = (8.0F + SEED_B[sBase] * 16.0F) * projScale;

            float x = centerX + Mth.cos(startAng) * startR;
            float y = centerY + topY + (SEED_C[sBase] - 0.35F) * 8.0F * projScale;
            float z = centerZ + Mth.sin(startAng) * startR;

            float dirAng = startAng + (SEED_D[sBase] - 0.5F) * 1.1F;
            int segs = 10;
            float stepLen = boltSpan / segs;

            bolt.mainCount = segs + 1;
            bolt.mx[0] = x;
            bolt.my[0] = y;
            bolt.mz[0] = z;

            float sumX = x, sumY = y, sumZ = z;
            bolt.branchCount = 0;

            for (int s = 1; s <= segs; s++) {
                int idx = (sBase + s * 13) & 1023;
                float jitterMag = (3.5F + scale.level * 0.7F) * projScale;
                float jx = (SEED_A[idx] - 0.5F) * jitterMag;
                float jy = (SEED_B[idx] - 0.54F) * jitterMag * 0.85F;
                float jz = (SEED_C[idx] - 0.5F) * jitterMag;

                x += Mth.cos(dirAng) * stepLen + jx;
                y += jy;
                z += Mth.sin(dirAng) * stepLen + jz;

                bolt.mx[s] = x;
                bolt.my[s] = y;
                bolt.mz[s] = z;
                sumX += x;
                sumY += y;
                sumZ += z;

                // Spawn 2-3 organic thinner forks branching directly off intermediate vertices (ZERO gap!)
                if (bolt.branchCount < BoltPolyline.MAX_BRANCHES && (s == 2 || s == 5 || s == 7)) {
                    int br = bolt.branchCount++;
                    int brSegs = 3 + (idx & 1);
                    bolt.branchLen[br] = brSegs + 1;
                    float bx = x, by = y, bz = z;
                    bolt.bx[br][0] = bx;
                    bolt.by[br][0] = by;
                    bolt.bz[br][0] = bz;

                    float brAng = dirAng + ((br % 2 == 0) ? 0.65F : -0.65F) + (SEED_D[idx] - 0.5F) * 0.45F;
                    float brStep = stepLen * 0.72F;
                    for (int k = 1; k <= brSegs; k++) {
                        int bIdx = (idx + k * 29 + br * 41) & 1023;
                        bx += Mth.cos(brAng) * brStep + (SEED_A[bIdx] - 0.5F) * jitterMag * 0.65F;
                        by += (SEED_B[bIdx] - 0.65F) * jitterMag * 0.75F;
                        bz += Mth.sin(brAng) * brStep + (SEED_C[bIdx] - 0.5F) * jitterMag * 0.65F;
                        bolt.bx[br][k] = bx;
                        bolt.by[br][k] = by;
                        bolt.bz[br][k] = bz;
                    }
                }
            }

            bolt.glowCenterX = sumX / bolt.mainCount;
            bolt.glowCenterY = sumY / bolt.mainCount;
            bolt.glowCenterZ = sumZ / bolt.mainCount;
            bolt.intensity = flashBoost;
        }
        return boltCount;
    }

    /**
     * Renders continuous, thin, camera-aligned additive lightning polylines + branches.
     * Consecutive segments share exact corner vertices -> ZERO gaps from ANY viewing angle!
     */
    private static void renderActiveBolts(PoseStack poseStack, MultiBufferSource bufferSource,
                                          RenderType lightningType, int boltCount, float projScale,
                                          float camRx, float camRy, float camRz, float aerialHaze) {
        VertexConsumer consumer = bufferSource.getBuffer(lightningType);
        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();

        float hazeFade = 1.0F - aerialHaze * 0.55F;

        for (int b = 0; b < boltCount; b++) {
            BoltPolyline bolt = ACTIVE_BOLTS[b];
            float alpha = Mth.clamp(bolt.intensity * hazeFade, 0.08F, 0.96F);

            // Outer soft electric-cyan halo (thin & crisp, NOT thick neon bars!)
            drawContinuousPolyline(
                    consumer, mat, bolt.mx, bolt.my, bolt.mz, bolt.mainCount,
                    0.58F * projScale, 0.14F * projScale,
                    0.46F, 0.72F, 1.00F, alpha * 0.34F,
                    camRx, camRy, camRz
            );
            // Razor-sharp bright white-blue plasma core
            drawContinuousPolyline(
                    consumer, mat, bolt.mx, bolt.my, bolt.mz, bolt.mainCount,
                    0.18F * projScale, 0.045F * projScale,
                    0.94F, 0.97F, 1.00F, alpha * 0.95F,
                    camRx, camRy, camRz
            );

            // Thinner branching forks
            for (int br = 0; br < bolt.branchCount; br++) {
                int len = bolt.branchLen[br];
                drawContinuousPolyline(
                        consumer, mat, bolt.bx[br], bolt.by[br], bolt.bz[br], len,
                        0.32F * projScale, 0.06F * projScale,
                        0.45F, 0.72F, 1.00F, alpha * 0.24F,
                        camRx, camRy, camRz
                );
                drawContinuousPolyline(
                        consumer, mat, bolt.bx[br], bolt.by[br], bolt.bz[br], len,
                        0.10F * projScale, 0.025F * projScale,
                        0.90F, 0.95F, 1.00F, alpha * 0.78F,
                        camRx, camRy, camRz
                );
            }
        }

        poseStack.popPose();
    }

    /**
     * Emits a continuous camera-facing ribbon along a 3D polyline using shared miter vertices
     * perpendicular to (cameraToPoint x segmentTangent), visible from every angle including directly underneath.
     */
    private static void drawContinuousPolyline(VertexConsumer consumer, Matrix4f mat,
                                               float[] px, float[] py, float[] pz, int count,
                                               float startHalfW, float endHalfW,
                                               float r, float g, float b, float baseAlpha,
                                               float fallbackRx, float fallbackRy, float fallbackRz) {
        if (count < 2) return;

        float prevLx = 0, prevLy = 0, prevLz = 0;
        float prevRx = 0, prevRy = 0, prevRz = 0;
        float prevA = baseAlpha;

        for (int i = 0; i < count; i++) {
            float frac = (float) i / (float) (count - 1);
            float halfW = Mth.lerp(frac, startHalfW, endHalfW);
            float a = baseAlpha * (1.0F - frac * 0.55F);

            // Smooth tangent using neighbors so joints miter cleanly without cracks
            int iPrev = Math.max(0, i - 1);
            int iNext = Math.min(count - 1, i + 1);
            float tx = px[iNext] - px[iPrev];
            float ty = py[iNext] - py[iPrev];
            float tz = pz[iNext] - pz[iPrev];

            // View vector from camera (origin in camera-relative space) to vertex P[i]
            float vx = px[i];
            float vy = py[i];
            float vz = pz[i];

            // Side vector = cross(view, tangent) -> always faces camera from ANY angle!
            float sx = vy * tz - vz * ty;
            float sy = vz * tx - vx * tz;
            float sz = vx * ty - vy * tx;
            float sLen = Mth.sqrt(sx * sx + sy * sy + sz * sz);
            if (sLen > 1e-4F) {
                sx /= sLen;
                sy /= sLen;
                sz /= sLen;
            } else {
                sx = fallbackRx;
                sy = fallbackRy;
                sz = fallbackRz;
            }

            float lx = px[i] - sx * halfW;
            float ly = py[i] - sy * halfW;
            float lz = pz[i] - sz * halfW;
            float rx = px[i] + sx * halfW;
            float ry = py[i] + sy * halfW;
            float rz = pz[i] + sz * halfW;

            if (i > 0) {
                addColorVertex(consumer, mat, prevLx, prevLy, prevLz, r, g, b, prevA);
                addColorVertex(consumer, mat, prevRx, prevRy, prevRz, r, g, b, prevA);
                addColorVertex(consumer, mat, rx, ry, rz, r, g, b, a);
                addColorVertex(consumer, mat, lx, ly, lz, r, g, b, a);
            }

            prevLx = lx;
            prevLy = ly;
            prevLz = lz;
            prevRx = rx;
            prevRy = ry;
            prevRz = rz;
            prevA = a;
        }
    }

    /**
     * Collects sculpted, volumetric supercell & wall cloud puffs with organic spiral structure,
     * 3 varied asymmetric cloud textures, per-puff roll rotation, natural EF0-EF5 color grading,
     * localized lightning illumination, and aerial perspective blending.
     */
    private static void collectSupercellPuffs(TornadoScale scale,
                                              float centerX, float centerY, float centerZ, float projScale,
                                              float axDirX, float axDirZ, float animTime, float strength,
                                              int activeBoltCount,
                                              float fogR, float fogG, float fogB, float aerialHaze) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        float qualityMult = switch (quality) {
            case LOW -> 0.62F;
            case MEDIUM -> 0.92F;
            case HIGH -> 1.22F;
        };

        float maxRadius = SUPERCELL_RADII[scale.level] * (0.48F + 0.52F * strength) * projScale;
        float topY = scale.height * projScale;
        float baseOmega = 0.0020F + scale.level * 0.0009F;

        // Natural storm color progression:
        // EF0-EF1: soft light/medium silver-grey cumulus (harmonious against blue sky — NEVER black!)
        // EF2-EF3: brooding steel-grey storm cloud
        // EF4-EF5: deep dramatic slate-blue supercell (with readable 3D cloud texture)
        float darkCore = switch (scale.level) {
            case 0 -> 0.88F;
            case 1 -> 0.78F;
            case 2 -> 0.64F;
            case 3 -> 0.52F;
            case 4 -> 0.41F;
            default -> 0.34F;
        };
        float baseR = Mth.clamp(darkCore * 0.93F, 0.22F, 0.96F);
        float baseG = Mth.clamp(darkCore * 0.96F, 0.24F, 0.98F);
        float baseB = Mth.clamp(darkCore * 1.04F, 0.28F, 1.00F);

        int tiers = scale.level >= 2 ? 5 : (scale.level == 1 ? 4 : 3);
        float glowRadSq = (46.0F + scale.level * 12.0F) * projScale;
        glowRadSq *= glowRadSq;

        for (int tier = 0; tier < tiers; tier++) {
            int count = Math.max(10, Math.round(TIER_COUNTS[tier] * (0.64F + scale.level * 0.12F) * qualityMult));
            float tierSpin = animTime * baseOmega * TIER_SPIN[tier];
            float yScale = (0.74F + scale.level * 0.12F) * projScale;

            for (int i = 0; i < count; i++) {
                int sIdx = (tier * 173 + i * 7 + 19) & 1023;
                float sA = SEED_A[sIdx];
                float sB = SEED_B[sIdx];
                float sC = SEED_C[sIdx];
                float sD = SEED_D[sIdx];

                float u = (float) i / (float) count;
                float rFrac = Mth.lerp(sB, TIER_R_MIN[tier], TIER_R_MAX[tier]);

                // Logarithmic spiral arm twist on mid/lower tiers creates dramatic mesocyclone bands
                // instead of flat concentric pancake rings!
                float spiralTwist = (tier == 1 || tier == 2) ? (rFrac * 2.15F) : (tier * 0.55F);
                float jitterAng = (sA - 0.5F) * (Mth.TWO_PI / count) * 1.15F;
                float angle = u * Mth.TWO_PI + tierSpin + spiralTwist + jitterAng;

                // Irregular billowing shelf periphery
                float contour = 1.0F
                        + 0.11F * Mth.sin(angle * 2.0F + tier * 1.3F)
                        + 0.08F * Mth.cos(angle * 3.0F - tier * 0.9F)
                        + 0.05F * Mth.sin(angle * 5.0F);
                float dist = rFrac * maxRadius * contour;

                // Slow organic cloud boiling vertical motion
                float billowY = Mth.sin(animTime * 0.022F + sC * Mth.TWO_PI) * 1.9F * projScale;
                float localY = Mth.lerp(sC, TIER_Y_LOW[tier], TIER_Y_HIGH[tier]) * yScale + billowY;

                // Wall cloud collar (tier 0) hugs the funnel centerline smoothly
                float offX = (tier == 0) ? TornadoRenderer.getFunnelOffsetX(scale, 0.88F, animTime) * projScale : 0.0F;
                float offZ = (tier == 0) ? TornadoRenderer.getFunnelOffsetZ(scale, 0.88F, animTime) * projScale : 0.0F;

                float px = centerX + offX + Mth.cos(angle) * dist;
                float py = centerY + topY + localY;
                float pz = centerZ + offZ + Mth.sin(angle) * dist;

                // Varied volumetric billowy proportions (NOT flat identical pancakes!)
                float puffW = (13.5F + scale.level * 5.6F) * TIER_SIZE[tier] * (0.78F + sA * 0.44F) * (0.52F + 0.48F * strength) * projScale;
                float aspect = switch (tier) {
                    case 0 -> 0.58F + sD * 0.22F; // deep billowy wall cloud puffs hugging funnel
                    case 4 -> 0.68F + sD * 0.22F; // tall towering cauliflower anvil crown
                    default -> 0.48F + sD * 0.18F; // sculpted turbulent shelf billows
                };
                float puffH = puffW * aspect;

                // Individual organic roll angle so every cloud puff has a distinct silhouette
                float rollAngle = (sD - 0.5F) * (tier == 0 ? 1.4F : 0.85F) + Mth.sin(animTime * 0.01F + sA * 6.28F) * 0.08F;

                // Directional sunlit rim vs shadowed storm underside shading
                float sideLight = 0.86F + 0.20F * (Mth.cos(angle) * 0.68F + Mth.sin(angle) * 0.73F);
                float shade = TIER_SHADE[tier] * sideLight * (0.88F + sB * 0.22F);

                // Localized lightning illumination: ONLY puffs near active lightning bolts glow from within!
                float localGlow = 0.0F;
                for (int b = 0; b < activeBoltCount; b++) {
                    BoltPolyline bolt = ACTIVE_BOLTS[b];
                    float ddx = px - bolt.glowCenterX;
                    float ddy = py - bolt.glowCenterY;
                    float ddz = pz - bolt.glowCenterZ;
                    float dSq = ddx * ddx + ddy * ddy + ddz * ddz;
                    float falloff = 1.0F / (1.0F + dSq / glowRadSq);
                    localGlow += bolt.intensity * falloff * falloff * 0.92F;
                }
                localGlow = Mth.clamp(localGlow, 0.0F, 0.95F);

                float cr = Mth.clamp(baseR * shade + localGlow * 0.66F, 0.12F, 1.0F);
                float cg = Mth.clamp(baseG * shade + localGlow * 0.78F, 0.14F, 1.0F);
                float cb = Mth.clamp(baseB * shade + localGlow * 0.98F, 0.18F, 1.0F);

                // Aerial perspective haze blend (slightly lighter on tall upper clouds than ground)
                float cloudHaze = Mth.clamp(aerialHaze * (0.94F - tier * 0.04F), 0.0F, 0.78F);
                cr = Mth.lerp(cloudHaze, cr, fogR);
                cg = Mth.lerp(cloudHaze, cg, fogG);
                cb = Mth.lerp(cloudHaze, cb, fogB);

                float alphaBase = (tier == 0 ? 0.90F : (tier == 3 ? 0.76F : 0.86F));
                float alpha = Mth.clamp(alphaBase * strength * (0.86F + sC * 0.14F), 0.08F, 0.93F);

                int quadIdx = (tier + i) % 3; // Rotate across all 3 asymmetric cloud textures
                boolean flipU = (sIdx & 1) == 0;

                addStormPuffSplit(
                        px, py, pz, centerX, centerZ, axDirX, axDirZ,
                        puffW, puffH, rollAngle, cr, cg, cb, alpha, quadIdx, flipU
                );
            }
        }
    }

    /**
     * Wraps the tornado funnel with soft, billowing condensation puffs climbing in a spiral
     * and forming a lush organic condensation collar where the funnel enters the wall cloud.
     * Eliminates the rigid "plastic tube" look!
     */
    private static void collectFunnelCondensationPuffs(TornadoScale scale,
                                                       float centerX, float centerY, float centerZ, float projScale,
                                                       float axDirX, float axDirZ,
                                                       float age, float animTime, float strength,
                                                       float flashBoost,
                                                       float fogR, float fogG, float fogB,
                                                       float aerialHaze, float baseHorizonFade) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int count = switch (quality) {
            case LOW -> 10;
            case MEDIUM -> 18;
            case HIGH -> 26;
        };

        float touchdown = TornadoRenderer.computeTouchdown(age);
        float minT = 1.0F - touchdown;
        float totalH = scale.height * projScale;
        float spinMult = 0.72F + scale.level * 0.34F;

        float baseR = Mth.clamp(scale.red * 1.06F + flashBoost * 0.22F, 0.16F, 0.96F);
        float baseG = Mth.clamp(scale.green * 1.08F + flashBoost * 0.26F, 0.18F, 0.98F);
        float baseB = Mth.clamp(scale.blue * 1.12F + flashBoost * 0.34F, 0.22F, 1.00F);

        for (int i = 0; i < count; i++) {
            int sIdx = (601 + i * 11) & 1023;
            float sA = SEED_A[sIdx];
            float sB = SEED_B[sIdx];
            float sC = SEED_C[sIdx];

            // Concentrate more puffs in the upper funnel collar (t = 0.65..0.95) for seamless wall-cloud merge!
            float rawCycle = (sA + animTime * 0.0045F * spinMult) % 1.0F;
            float hFrac = (i % 3 == 0)
                    ? Mth.lerp(rawCycle, 0.66F, 0.96F) // collar condensation puffs
                    : Mth.lerp(rawCycle, Math.max(0.14F, minT + 0.08F), 0.92F); // climbing vortex veil

            if (hFrac < minT + 0.04F) continue;

            float fRad = scale.getFunnelRadiusAt(hFrac) * (0.55F + 0.45F * strength) * projScale;
            float offX = TornadoRenderer.getFunnelOffsetX(scale, hFrac, animTime) * projScale;
            float offZ = TornadoRenderer.getFunnelOffsetZ(scale, hFrac, animTime) * projScale;

            float ang = sB * Mth.TWO_PI + animTime * (0.045F * spinMult) + hFrac * 4.2F;
            float orbitR = fRad * (0.82F + sC * 0.42F);

            float px = centerX + offX + Mth.cos(ang) * orbitR;
            float py = centerY + hFrac * totalH;
            float pz = centerZ + offZ + Mth.sin(ang) * orbitR;

            float puffW = fRad * (0.85F + sC * 0.65F) + (2.5F + scale.level * 1.2F) * projScale;
            float puffH = puffW * (0.65F + sB * 0.25F);
            float rollAngle = animTime * 0.02F * ((i % 2 == 0) ? 1.0F : -1.0F) + sA * Mth.TWO_PI;

            // Smooth alpha envelope (soft around lower column, denser at collar)
            float env = Mth.sin(Mth.clamp(rawCycle, 0.0F, 1.0F) * Mth.PI);
            float collarBoost = hFrac > 0.68F ? 1.35F : 0.85F;
            float bFade = Mth.lerp(baseHorizonFade, 1.0F, smoothstep(0.0F, 0.22F, hFrac));
            float alpha = Mth.clamp(0.38F * env * collarBoost * strength * bFade, 0.02F, 0.64F);

            float shade = (0.78F + 0.22F * Mth.cos(ang - 0.7F)) * (hFrac > 0.72F ? 0.84F : 1.02F);
            float haze = Mth.clamp(aerialHaze * (1.10F - hFrac * 0.20F), 0.0F, 0.82F);
            float cr = Mth.lerp(haze, baseR * shade, fogR);
            float cg = Mth.lerp(haze, baseG * shade, fogG);
            float cb = Mth.lerp(haze, baseB * shade, fogB);

            addStormPuffSplit(
                    px, py, pz, centerX, centerZ, axDirX, axDirZ,
                    puffW, puffH, rollAngle, cr, cg, cb, alpha, i % 3, (i & 1) == 0
            );
        }
    }

    /**
     * Volumetric churning ground dust & debris cloud hugging the tornado base.
     * Completely replaces the old low-poly faceted debris bowl with dozens of soft,
     * swirling dust billboards — plus a soft horizon mist cushion when distant so the
     * tornado NEVER looks like it is floating above the terrain cutoff!
     */
    private static void collectGroundDustCloudPuffs(TornadoScale scale,
                                                    float centerX, float centerY, float centerZ, float projScale,
                                                    float axDirX, float axDirZ,
                                                    float age, float animTime, float strength,
                                                    float flashBoost,
                                                    float fogR, float fogG, float fogB,
                                                    float aerialHaze, float baseHorizonFade) {
        float touchdown = TornadoRenderer.computeTouchdown(age);
        if (touchdown <= 0.60F) {
            return;
        }
        // Smooth cubic ramp on touchdown -> ZERO sudden darkening pop during formation (video_01)!
        float tNorm = smoothstep(0.60F, 1.0F, touchdown);
        float debrisStrength = tNorm * tNorm * strength;
        if (debrisStrength <= 0.02F) {
            return;
        }

        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int dustCount = switch (quality) {
            case LOW -> 16;
            case MEDIUM -> 26;
            case HIGH -> 36;
        };

        float baseR = scale.baseRadius * (0.58F + 0.42F * strength) * projScale;
        float maxCloudH = (4.8F + scale.level * 2.4F) * projScale;
        float spinMult = 0.85F + scale.level * 0.35F;

        float dr = Mth.clamp(scale.debrisRed + flashBoost * 0.16F, 0.16F, 0.88F);
        float dg = Mth.clamp(scale.debrisGreen + flashBoost * 0.16F, 0.15F, 0.85F);
        float db = Mth.clamp(scale.debrisBlue + flashBoost * 0.20F, 0.14F, 0.82F);

        for (int i = 0; i < dustCount; i++) {
            int sIdx = (811 + i * 17) & 1023;
            float sA = SEED_A[sIdx];
            float sB = SEED_B[sIdx];
            float sC = SEED_C[sIdx];
            float sD = SEED_D[sIdx];

            // Two concentric swirling dust layers: inner dense churning core + outer boiling skirt
            boolean outer = (i % 3 == 0);
            float ang = (i / (float) dustCount) * Mth.TWO_PI
                    + animTime * (outer ? 0.048F : 0.082F) * spinMult
                    + sA * 1.2F;

            float radMult = outer ? (1.45F + sB * 1.25F) : (0.65F + sB * 0.95F);
            float dist = baseR * radMult;

            // Gentle rising & churning motion
            float liftPhase = (sC + animTime * 0.012F * spinMult) % 1.0F;
            float py = centerY + (0.6F + liftPhase * maxCloudH * (outer ? 0.82F : 1.05F));
            float px = centerX + Mth.cos(ang) * dist;
            float pz = centerZ + Mth.sin(ang) * dist;

            float puffW = baseR * (outer ? (0.95F + sD * 0.65F) : (0.72F + sD * 0.50F)) + (1.6F + scale.level * 0.6F) * projScale;
            float puffH = puffW * (0.62F + sB * 0.24F);
            float rollAngle = animTime * (outer ? -0.035F : 0.055F) * ((i & 1) == 0 ? 1.0F : -1.0F) + sD * Mth.TWO_PI;

            // Soft fade-in at ground & fade-out as dust rises and disperses
            float lifeEnv = smoothstep(0.0F, 0.18F, liftPhase) * (1.0F - smoothstep(0.68F, 1.0F, liftPhase));
            float baseA = (outer ? 0.44F : 0.68F) * scale.debrisAlpha * debrisStrength * (0.35F + 0.65F * lifeEnv);

            // Fade dust slightly softer when far beyond terrain edge so it dissolves into horizon mist
            baseA *= Mth.lerp(baseHorizonFade, 1.0F, 0.62F);

            float shade = 0.80F + 0.24F * (Mth.cos(ang) * 0.65F + Mth.sin(ang) * 0.75F);
            // Stronger aerial haze at ground level (atmospheric perspective!)
            float haze = Mth.clamp(aerialHaze * 1.18F + baseHorizonFade * 0.22F, 0.0F, 0.88F);

            float cr = Mth.lerp(haze, dr * shade, fogR);
            float cg = Mth.lerp(haze, dg * shade, fogG);
            float cb = Mth.lerp(haze, db * shade, fogB);

            addStormPuffSplit(
                    px, py, pz, centerX, centerZ, axDirX, axDirZ,
                    puffW, puffH, rollAngle, cr, cg, cb, Mth.clamp(baseA, 0.02F, 0.78F),
                    QUAD_DUST, (i & 1) == 0
            );
        }

        // Distant horizon mist anchor: when the tornado is beyond loaded terrain distance,
        // wrap the foot in a wide, ultra-soft fog-colored mist veil so it NEVER looks floating!
        if (baseHorizonFade > 0.06F) {
            int mistCount = 8;
            for (int i = 0; i < mistCount; i++) {
                float ang = (i / (float) mistCount) * Mth.TWO_PI + animTime * 0.015F;
                float dist = baseR * (1.1F + (i % 2) * 1.4F);
                float px = centerX + Mth.cos(ang) * dist;
                float py = centerY + (1.0F + (i % 3) * 2.2F) * projScale;
                float pz = centerZ + Mth.sin(ang) * dist;

                float puffW = baseR * 2.4F + 14.0F * projScale;
                float puffH = puffW * 0.44F;
                float alpha = 0.42F * baseHorizonFade * debrisStrength;

                // Blend 88% toward exact horizon fog color so base merges seamlessly into horizon haze
                float cr = Mth.lerp(0.88F, dr, fogR);
                float cg = Mth.lerp(0.88F, dg, fogG);
                float cb = Mth.lerp(0.88F, db, fogB);

                addStormPuffSplit(
                        px, py, pz, centerX, centerZ, axDirX, axDirZ,
                        puffW, puffH, (i * 0.7F), cr, cg, cb, alpha,
                        i % 3, (i & 1) == 0
                );
            }
        }
    }

    private static void addStormPuffSplit(float px, float py, float pz,
                                          float centerX, float centerZ,
                                          float axDirX, float axDirZ,
                                          float puffW, float puffH, float rollAngle,
                                          float r, float g, float b, float a,
                                          int quadIdx, boolean flipU) {
        double distSq = (double) px * px + (double) py * py + (double) pz * pz;
        // Gently fade puffs extremely close to camera lens to prevent harsh screen-filling pops
        if (distSq < 12.0) {
            float nearFade = Mth.clamp((float) ((Math.sqrt(distSq) - 1.5) / 2.0), 0.0F, 1.0F);
            a *= nearFade;
            if (a <= 0.01F) return;
        }

        CloudPuff puff = STORM_POOL.obtain();
        puff.set(px, py, pz, puffW, puffH, rollAngle, r, g, b, a, distSq, quadIdx, flipU);

        // Positive dot product means behind the tornado centerline relative to the camera
        float relDepth = (px - centerX) * axDirX + (pz - centerZ) * axDirZ;
        if (relDepth > 0.0F) {
            BACK_PUFFS.add(puff);
        } else {
            FRONT_PUFFS.add(puff);
        }
    }

    /**
     * Renders a seamless storm overcast sky dome that fades smoothly to ALPHA = 0.0 at the horizon
     * using the exact current fog color — ZERO hard horizontal horizon band/step!
     */
    private static void renderStormSkyOvercast(PoseStack poseStack, MultiBufferSource bufferSource,
                                               float stormIntensity, float flashIntensity, int dominantScale,
                                               float fogR, float fogG, float fogB) {
        VertexConsumer consumer = bufferSource.getBuffer(ModRenderTypes.skyDome());
        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();

        float darkScale = 0.36F + dominantScale * 0.10F;
        float maxAlpha = Mth.clamp(stormIntensity * darkScale * 0.86F, 0.0F, 0.84F);

        float topR = dominantScale >= 4 ? 0.12F : (dominantScale >= 2 ? 0.18F : 0.34F);
        float topG = dominantScale >= 4 ? 0.15F : (dominantScale >= 2 ? 0.22F : 0.38F);
        float topB = dominantScale >= 4 ? 0.20F : (dominantScale >= 2 ? 0.28F : 0.45F);

        if (flashIntensity > 0.01F) {
            float fl = Mth.clamp(flashIntensity * 0.45F, 0.0F, 0.55F);
            topR = Mth.lerp(fl, topR, 0.70F);
            topG = Mth.lerp(fl, topG, 0.80F);
            topB = Mth.lerp(fl, topB, 0.96F);
        }

        float radius = 64.0F;
        int slices = 16;
        int stacks = 8;
        for (int st = 0; st < stacks; st++) {
            float t0 = st / (float) stacks;
            float t1 = (st + 1) / (float) stacks;
            // Start cleanly at horizon (phi = -0.02) with alpha = 0.0 -> ZERO step!
            float phi0 = -0.02F + t0 * (Mth.HALF_PI + 0.02F);
            float phi1 = -0.02F + t1 * (Mth.HALF_PI + 0.02F);

            float y0 = Mth.sin(phi0) * radius;
            float r0 = Mth.cos(phi0) * radius;
            float y1 = Mth.sin(phi1) * radius;
            float r1 = Mth.cos(phi1) * radius;

            float s0 = t0 * t0 * (3.0F - 2.0F * t0);
            float s1 = t1 * t1 * (3.0F - 2.0F * t1);

            float rCol0 = Mth.lerp(s0, fogR, topR);
            float gCol0 = Mth.lerp(s0, fogG, topG);
            float bCol0 = Mth.lerp(s0, fogB, topB);
            float a0 = maxAlpha * s0;

            float rCol1 = Mth.lerp(s1, fogR, topR);
            float gCol1 = Mth.lerp(s1, fogG, topG);
            float bCol1 = Mth.lerp(s1, fogB, topB);
            float a1 = maxAlpha * s1;

            for (int sl = 0; sl < slices; sl++) {
                float th0 = (sl / (float) slices) * Mth.TWO_PI;
                float th1 = ((sl + 1) / (float) slices) * Mth.TWO_PI;
                float c0 = Mth.cos(th0), sn0 = Mth.sin(th0);
                float c1 = Mth.cos(th1), sn1 = Mth.sin(th1);

                addColorVertex(consumer, mat, c0 * r0, y0, sn0 * r0, rCol0, gCol0, bCol0, a0);
                addColorVertex(consumer, mat, c1 * r0, y0, sn1 * r0, rCol0, gCol0, bCol0, a0);
                addColorVertex(consumer, mat, c1 * r1, y1, sn1 * r1, rCol1, gCol1, bCol1, a1);
                addColorVertex(consumer, mat, c0 * r1, y1, sn0 * r1, rCol1, gCol1, bCol1, a1);
            }
        }

        poseStack.popPose();
    }

    /**
     * Natural horizontal cumulus cloud banks drifting organically across the Overworld sky.
     * Uses 3 asymmetric cloud textures, per-cluster random yaw orientation, per-puff roll rotation,
     * bright sunlit clear-day shading, horizon fog blending, and frustum culling.
     */
    private static void renderAmbientSkyClouds(PoseStack poseStack, MultiBufferSource bufferSource,
                                               Camera camera, Frustum frustum, ClientLevel level,
                                               float skyClock, float stormIntensity, float flashIntensity,
                                               int dominantScale, float fogR, float fogG, float fogB,
                                               float farClip) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int clusterCount = switch (quality) {
            case LOW -> 14;
            case MEDIUM -> 22;
            case HIGH -> 30;
        };
        int puffsPerCluster = quality == TornadoPerformance.Quality.LOW ? 4 : 6;

        Vec3 camPos = camera.getPosition();
        Vector3f camLeft = camera.getLeftVector();
        Vector3f camUp = camera.getUpVector();
        float rx = -camLeft.x(), ry = -camLeft.y(), rz = -camLeft.z();
        float ux = camUp.x(), uy = camUp.y(), uz = camUp.z();

        // Bright sunlit white daytime cumulus that transitions naturally into storm slate during tornadoes
        float dayBrightness = Mth.clamp(level.getSkyDarken() < 6 ? 1.0F - level.getSkyDarken() * 0.11F : 0.32F, 0.24F, 1.0F);
        float stormDark = 1.0F - stormIntensity * (0.36F + dominantScale * 0.065F);

        float baseR = Mth.clamp(dayBrightness * stormDark * 0.99F + flashIntensity * 0.34F, 0.18F, 1.0F);
        float baseG = Mth.clamp(dayBrightness * stormDark * 1.00F + flashIntensity * 0.38F, 0.20F, 1.0F);
        float baseB = Mth.clamp(dayBrightness * stormDark * 1.02F + flashIntensity * 0.48F, 0.24F, 1.0F);

        // Keep cloud span cleanly inside farClip so clouds never clip even on 4-chunk render distance
        float cellSpan = Math.min(440.0F, farClip * 1.45F);
        float halfSpan = cellSpan * 0.5F;
        float driftSpeed = 0.055F + stormIntensity * (0.12F + dominantScale * 0.055F);
        // Fixed world altitude so players can fly above or through the cloud deck!
        float cloudAltitude = 148.0F;

        SKY_POOL.reset();
        SKY_PUFFS.clear();

        for (int i = 0; i < clusterCount; i++) {
            int sIdx = (i * 23 + 7) & 1023;
            float sA = SEED_A[sIdx];
            float sB = SEED_B[sIdx];
            float sC = SEED_C[sIdx];
            float sD = SEED_D[sIdx];

            double worldX = sA * cellSpan + skyClock * driftSpeed;
            double worldZ = sB * cellSpan + skyClock * driftSpeed * 0.28F;

            float relX = (float) wrap(worldX - camPos.x, cellSpan);
            float relZ = (float) wrap(worldZ - camPos.z, cellSpan);
            float horizDist = Mth.sqrt(relX * relX + relZ * relZ);

            float edgeFade = smoothstep(halfSpan * 0.96F, halfSpan * 0.62F, horizDist);
            if (edgeFade <= 0.02F) continue;

            float relY = (cloudAltitude + (sC - 0.5F) * 18.0F) - (float) camPos.y;
            float baseW = (20.0F + sC * 24.0F) * (1.0F + stormIntensity * 0.24F);

            // Frustum culling per cloud bank
            double wx = camPos.x + relX;
            double wy = camPos.y + relY;
            double wz = camPos.z + relZ;
            double cRad = baseW * 1.8;
            if (!frustum.isVisible(new AABB(wx - cRad, wy - baseW, wz - cRad, wx + cRad, wy + baseW, wz + cRad))) {
                continue;
            }

            // Per-cluster random yaw so every cloud bank has a unique horizontal shape (breaks repetition!)
            float clusterYaw = sD * Mth.TWO_PI;
            float cy = Mth.cos(clusterYaw);
            float sy = Mth.sin(clusterYaw);

            // Horizon atmospheric blend so distant sky clouds melt organically into the blue sky
            float skyFogBlend = smoothstep(halfSpan * 0.45F, halfSpan * 0.95F, horizDist) * 0.68F;
            float alpha = Mth.clamp((0.80F + stormIntensity * 0.12F) * edgeFade, 0.0F, 0.92F);

            for (int k = 0; k < puffsPerCluster; k++) {
                int pSeed = (sIdx + k * 31) & 1023;
                float lx = SKY_OX[k] * baseW * (0.85F + SEED_A[pSeed] * 0.35F);
                float lz = SKY_OZ[k] * baseW * (0.85F + SEED_B[pSeed] * 0.35F);

                float px = relX + (lx * cy - lz * sy);
                float py = relY + SKY_OY[k] * baseW * 0.52F + (SEED_C[pSeed] - 0.5F) * 2.5F;
                float pz = relZ + (lx * sy + lz * cy);

                float pw = baseW * SKY_OS[k] * (0.84F + SEED_D[pSeed] * 0.32F);
                float ph = pw * (0.52F + SEED_A[pSeed] * 0.16F);
                float roll = (SEED_B[pSeed] - 0.5F) * 0.70F;

                float sh = SKY_SH[k];
                // Subtle cool sky-blue shadow tint on lower puffs on clear days
                float r = Mth.lerp(skyFogBlend, Mth.clamp(baseR * sh * (k <= 2 ? 0.96F : 1.0F), 0.0F, 1.0F), fogR);
                float g = Mth.lerp(skyFogBlend, Mth.clamp(baseG * sh * (k <= 2 ? 0.98F : 1.0F), 0.0F, 1.0F), fogG);
                float b = Mth.lerp(skyFogBlend, Mth.clamp(baseB * sh, 0.0F, 1.0F), fogB);

                double distSq = (double) px * px + (double) py * py + (double) pz * pz;
                CloudPuff puff = SKY_POOL.obtain();
                puff.set(px, py, pz, pw, ph, roll, r, g, b, alpha, distSq, (i + k) % 3, (pSeed & 1) == 0);
                SKY_PUFFS.add(puff);
            }
        }

        if (!SKY_PUFFS.isEmpty()) {
            SKY_PUFFS.sort(BACK_TO_FRONT);
            drawPuffList(poseStack, bufferSource, ModRenderTypes.volumetricCloud(CLOUDS_ATLAS_TEX), SKY_PUFFS, rx, ry, rz, ux, uy, uz);
        }
    }

    private static void drawPuffList(PoseStack poseStack, MultiBufferSource bufferSource,
                                     RenderType renderType, List<CloudPuff> puffs,
                                     float rx, float ry, float rz,
                                     float ux, float uy, float uz) {
        VertexConsumer consumer = bufferSource.getBuffer(renderType);
        poseStack.pushPose();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        for (int i = 0; i < puffs.size(); i++) {
            CloudPuff p = puffs.get(i);
            drawRotatedBillboardQuad(
                    consumer, mat, normalMat,
                    p.x, p.y, p.z, p.halfW, p.halfH,
                    p.rollCos, p.rollSin,
                    rx, ry, rz, ux, uy, uz,
                    p.r, p.g, p.b, p.a,
                    p.quadIdx, p.flipU
            );
        }

        poseStack.popPose();
    }

    private static void drawRotatedBillboardQuad(VertexConsumer consumer, Matrix4f mat, Matrix3f normalMat,
                                                 float cx, float cy, float cz,
                                                 float halfW, float halfH,
                                                 float rollCos, float rollSin,
                                                 float rx, float ry, float rz,
                                                 float ux, float uy, float uz,
                                                 float r, float g, float b, float a,
                                                 int quadIdx, boolean flipU) {
        // In-plane rotated right and up basis vectors
        float bx = (rx * rollCos + ux * rollSin) * halfW;
        float by = (ry * rollCos + uy * rollSin) * halfW;
        float bz = (rz * rollCos + uz * rollSin) * halfW;

        float tx = (-rx * rollSin + ux * rollCos) * halfH;
        float ty = (-ry * rollSin + uy * rollCos) * halfH;
        float tz = (-rz * rollSin + uz * rollCos) * halfH;

        float u0 = flipU ? ATLAS_U1[quadIdx] : ATLAS_U0[quadIdx];
        float u1 = flipU ? ATLAS_U0[quadIdx] : ATLAS_U1[quadIdx];
        float v0 = ATLAS_V0[quadIdx];
        float v1 = ATLAS_V1[quadIdx];

        float cr = Mth.clamp(r, 0.0F, 1.0F);
        float cg = Mth.clamp(g, 0.0F, 1.0F);
        float cb = Mth.clamp(b, 0.0F, 1.0F);
        float ca = Mth.clamp(a, 0.0F, 1.0F);

        addBlockVertex(consumer, mat, normalMat, cx - bx - tx, cy - by - ty, cz - bz - tz, cr, cg, cb, ca, u0, v1);
        addBlockVertex(consumer, mat, normalMat, cx + bx - tx, cy + by - ty, cz + bz - tz, cr, cg, cb, ca, u1, v1);
        addBlockVertex(consumer, mat, normalMat, cx + bx + tx, cy + by + ty, cz + bz + tz, cr, cg, cb, ca, u1, v0);
        addBlockVertex(consumer, mat, normalMat, cx - bx + tx, cy - by + ty, cz - bz + tz, cr, cg, cb, ca, u0, v0);
    }

    private static void addBlockVertex(VertexConsumer consumer, Matrix4f mat, Matrix3f normalMat,
                                       float x, float y, float z,
                                       float r, float g, float b, float a,
                                       float u, float v) {
        consumer.vertex(mat, x, y, z)
                .color(r, g, b, a)
                .uv(u, v)
                .uv2(LightTexture.FULL_BRIGHT)
                .normal(normalMat, 0.0F, 1.0F, 0.0F)
                .endVertex();
    }

    private static void addColorVertex(VertexConsumer consumer, Matrix4f mat,
                                       float x, float y, float z,
                                       float r, float g, float b, float a) {
        consumer.vertex(mat, x, y, z)
                .color(Mth.clamp(r, 0.0F, 1.0F), Mth.clamp(g, 0.0F, 1.0F), Mth.clamp(b, 0.0F, 1.0F), Mth.clamp(a, 0.0F, 1.0F))
                .endVertex();
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (edge0 == edge1) return x < edge0 ? 0.0F : 1.0F;
        float t = Mth.clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    private static double wrap(double val, double span) {
        double half = span * 0.5;
        double m = ((val + half) % span + span) % span;
        return m - half;
    }
}
