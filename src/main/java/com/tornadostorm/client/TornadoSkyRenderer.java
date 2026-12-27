package com.tornadostorm.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.storm.StormStage;
import com.tornadostorm.tornado.TornadoScale;
import com.tornadostorm.tornado.TornadoType;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Tornado Storm v5.0.0 Unified ProtoManly-Style Volumetric Sky, Storm Lifecycle & Tornado Renderer.
 *
 * Architectural highlights:
 * - Stage 2 runs at RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS (after all opaque terrain/trees/houses,
 *   BEFORE vanilla LightningBoltRenderer's COLOR_DEPTH_WRITE pass -> ZERO black lightning cutouts!).
 * - Post-projScale frustum culling guarantees full 950-block visibility even on 4-chunk mobile render distance.
 * - Camera-altitude-sorted 3-layer Supercell Canopy (Overshooting Mesocyclone Dome, Anvil Crown, Stepped Base)
 *   eliminates white dome bleed through the dark underside while showing dramatic mesocyclone elevation from side/far.
 * - Cohesive bright snow-white ProtoManly Cumulus banks, towering Cumulonimbus with grand spreading Anvils,
 *   and ultra-soft 4-edge-feathered billboard Rain Shaft curtains (zero hard cone edges, 20x lower overdraw!).
 * - Deterministic parentStormId pairing + distance LOD (>260m) for smooth FPS on MediaTek Helio G99 / GL4ES.
 */
@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class TornadoSkyRenderer {

    private static final ResourceLocation CLOUDS_ATLAS_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/clouds_atlas.png");
    private static final ResourceLocation SUPERCELL_CANOPY_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/supercell_canopy.png");
    private static final ResourceLocation RAIN_SHAFT_TEX =
            new ResourceLocation(TornadoStormMod.MOD_ID, "textures/entity/rain_shaft.png");

    private static final double MAX_LONG_RANGE_DIST = 950.0;

    // 2x2 atlas UV quadrants with safe 8px transparent inset
    private static final float[] ATLAS_U0 = {0.016F, 0.516F, 0.016F, 0.516F};
    private static final float[] ATLAS_U1 = {0.484F, 0.984F, 0.484F, 0.984F};
    private static final float[] ATLAS_V0 = {0.016F, 0.016F, 0.516F, 0.516F};
    private static final float[] ATLAS_V1 = {0.484F, 0.484F, 0.984F, 0.984F};
    private static final int QUAD_CUMULUS = 0;
    private static final int QUAD_SHELF = 1;
    private static final int QUAD_TURRET = 2;
    private static final int QUAD_DUST = 3;

    // Precomputed deterministic RNG tables
    private static final int SEED_COUNT = 1024;
    private static final float[] SEED_A = new float[SEED_COUNT];
    private static final float[] SEED_B = new float[SEED_COUNT];
    private static final float[] SEED_C = new float[SEED_COUNT];
    private static final float[] SEED_D = new float[SEED_COUNT];

    private static final float[] SUPERCELL_RADII = {76.0F, 124.0F, 172.0F, 220.0F, 268.0F, 316.0F};

    // Continuous 11-ring sculpted Mothership supercell canopy profile (ZERO sky holes, harmonious wall-cloud shading!)
    private static final float[] CANOPY_R           = {0.00F, 0.09F, 0.19F, 0.29F, 0.40F, 0.52F, 0.64F, 0.76F, 0.87F, 0.96F, 1.05F};
    private static final float[] CANOPY_Y_BASE      = {-6.0F, -6.5F, -3.5F,  2.5F,  5.0F, 12.0F, 14.5F, 21.5F, 25.0F, 29.0F, 32.5F};
    private static final float[] CANOPY_Y_CROWN     = {44.0F, 45.5F, 43.0F, 39.0F, 36.0F, 33.0F, 31.0F, 29.5F, 29.5F, 30.5F, 32.0F};
    private static final float[] CANOPY_ALPHA_BASE  = {0.99F, 0.99F, 0.99F, 0.99F, 0.98F, 0.97F, 0.94F, 0.86F, 0.66F, 0.30F, 0.00F};
    private static final float[] CANOPY_ALPHA_CROWN = {0.96F, 0.96F, 0.95F, 0.93F, 0.88F, 0.80F, 0.68F, 0.48F, 0.26F, 0.10F, 0.00F};
    // Smooth brooding transition from wall cloud center out across stepped Mothership shelf rings (no harsh charcoal lump!)
    private static final float[] CANOPY_SHADE_BASE  = {0.62F, 0.66F, 0.74F, 0.94F, 0.74F, 0.98F, 0.78F, 1.02F, 0.86F, 1.04F, 1.08F};
    private static final float[] CANOPY_SHADE_CROWN = {1.24F, 1.22F, 1.16F, 1.10F, 1.04F, 1.00F, 0.98F, 0.98F, 1.00F, 1.04F, 1.08F};

    // Elevated Overshooting Mesocyclone Dome profile (rises visibly above the anvil from side/far views!)
    private static final float[] MESO_DOME_R     = {0.00F, 0.07F, 0.15F, 0.24F, 0.34F};
    private static final float[] MESO_DOME_Y     = {1.00F, 0.94F, 0.72F, 0.34F, 0.00F};
    private static final float[] MESO_DOME_ALPHA = {0.96F, 0.95F, 0.90F, 0.66F, 0.00F};
    private static final float[] MESO_DOME_SHADE = {1.30F, 1.24F, 1.12F, 0.96F, 0.88F};

    // Supercell relief puff tier templates (well-integrated wall cloud + shelf rims + anvil billows)
    private static final float[] TIER_R_MIN  = {0.03F, 0.17F, 0.37F, 0.61F, 0.10F};
    private static final float[] TIER_R_MAX  = {0.20F, 0.43F, 0.69F, 0.97F, 0.56F};
    private static final float[] TIER_Y_LOW  = {-7.5F,  1.0F,  9.5F, 18.0F, 30.0F};
    private static final float[] TIER_Y_HIGH = { 3.5F, 11.0F, 20.5F, 30.0F, 52.0F};
    private static final float[] TIER_SPIN   = { 2.00F,  1.25F, 0.80F, 0.45F, 0.35F};
    private static final float[] TIER_SHADE  = { 0.72F,  0.80F, 0.96F, 0.86F, 1.22F};
    private static final float[] TIER_SIZE   = { 0.82F,  1.02F, 1.20F, 1.32F, 1.36F};
    private static final int[]   TIER_COUNTS = { 13,     17,    22,    24,    16   };

    // Ambient distant cumulus banks (plump cohesive flat-base white clusters!)
    private static final float[] SKY_OX = {  0.00F, -0.58F,  0.56F, -0.24F,  0.26F };
    private static final float[] SKY_OY = {  0.00F,  0.00F,  0.00F,  0.26F,  0.22F };
    private static final float[] SKY_OZ = {  0.00F,  0.20F, -0.20F, -0.22F,  0.22F };
    private static final float[] SKY_OS = {  1.00F,  0.82F,  0.80F,  0.74F,  0.70F };
    private static final float[] SKY_SH = {  0.96F,  0.94F,  0.95F,  1.02F,  1.02F };

    static {
        Random rng = new Random(420691337L);
        for (int i = 0; i < SEED_COUNT; i++) {
            SEED_A[i] = rng.nextFloat();
            SEED_B[i] = rng.nextFloat();
            SEED_C[i] = rng.nextFloat();
            SEED_D[i] = rng.nextFloat();
        }
    }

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

    private static final class PuffPool {
        private final List<CloudPuff> storage = new ArrayList<>(768);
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

    private static final class RenderTornado {
        int entityId;
        int parentStormId;
        double worldX, worldY, worldZ;
        double relX, relY, relZ;
        double dist3D;
        TornadoScale scale;
        TornadoType type;
        float age;
        float descentProgress;
        float animTime;
        float strength;
        float flashBoost;
        boolean pairedWithStorm;
    }

    private static final class RenderUnit {
        ClientStormTracker.TrackedStorm storm;
        RenderTornado tornado;
        double worldX, worldY, worldZ;
        double relX, relY, relZ;
        double dist3D;
        float radius;
        float topHeight;
        StormStage stage;
        float stageProgress;
        float intensity;
        float mesoStrength;
        float rainIntensity;
        float moveDirX, moveDirZ;
        float rotationAngle;
    }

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
    private static final List<CloudPuff> BACK_PUFFS = new ArrayList<>(384);
    private static final List<CloudPuff> FRONT_PUFFS = new ArrayList<>(384);
    private static final List<RenderTornado> RENDER_TORNADOES = new ArrayList<>(16);
    private static final List<RenderUnit> RENDER_UNITS = new ArrayList<>(24);
    private static final Map<Integer, RenderUnit> UNIT_BY_STORM_ID = new HashMap<>(16);
    private static final Set<Integer> SEEN_IDS = new HashSet<>(16);
    private static final BoltPolyline[] ACTIVE_BOLTS = {new BoltPolyline(), new BoltPolyline()};

    private static final Comparator<CloudPuff> BACK_TO_FRONT =
            (a, b) -> Double.compare(b.distSq, a.distSq);
    private static final Comparator<RenderUnit> FARTHEST_FIRST =
            (a, b) -> Double.compare(b.dist3D, a.dist3D);

    private TornadoSkyRenderer() {}

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            return;
        }

        // Stage 2 runs at AFTER_CUTOUT_BLOCKS (after all terrain/buildings/trees, BEFORE vanilla
        // LightningBoltRenderer's COLOR_DEPTH_WRITE pass -> ZERO black lightning cutouts through clouds!)
        RenderLevelStageEvent.Stage stage = event.getStage();
        if (stage != RenderLevelStageEvent.Stage.AFTER_SKY
                && stage != RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS) {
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

        float skyClock = (float) ((level.getGameTime() % 240000L) + partialTick);
        float dayBrightness = computeDayBrightness(level);

        // === STAGE 1: Storm Sky Gradient Dome + Light Ambient Horizon Cumulus ===
        if (stage == RenderLevelStageEvent.Stage.AFTER_SKY) {
            if (!hasNormalSky || isUnderground) {
                return;
            }

            float stormIntensity = TornadoAtmosphereEvents.getStormIntensity();
            float flashIntensity = TornadoAtmosphereEvents.getFlashIntensity();
            int dominantScale = TornadoAtmosphereEvents.getDominantScale();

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
                            poseStack, bufferSource, camera, frustum, dayBrightness,
                            skyClock, stormIntensity, flashIntensity, dominantScale,
                            fogR, fogG, fogB, farClip,
                            ClientStormTracker.getActiveStorms()
                    );
                    bufferSource.endBatch(ModRenderTypes.volumetricCloud(CLOUDS_ATLAS_TEX));
                }
            } finally {
                RenderSystem.setShaderFogStart(prevFogStart);
                RenderSystem.setShaderFogEnd(prevFogEnd);
            }
            return;
        }

        // === STAGE 2: Unified Storm Cells (Cumulus / Cumulonimbus / Supercell / Dissipating) + All Tornadoes (0..950m) ===
        collectUnifiedRenderUnits(level, camPos, partialTick, hasNormalSky);
        if (RENDER_UNITS.isEmpty()) {
            return;
        }

        RENDER_UNITS.sort(FARTHEST_FIRST);

        if (isUnderground && RENDER_UNITS.get(RENDER_UNITS.size() - 1).dist3D > 48.0) {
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
        RenderType canopyType = ModRenderTypes.volumetricCloud(SUPERCELL_CANOPY_TEX);
        RenderType rainType = ModRenderTypes.volumetricCloud(RAIN_SHAFT_TEX);
        RenderType funnelType = ModRenderTypes.volumetricFunnelCulled(TornadoRenderer.FUNNEL_TEX);
        RenderType lightningType = ModRenderTypes.lightningAdditive();

        try {
            RenderSystem.setShaderFogStart(farClip * 1.45F);
            RenderSystem.setShaderFogEnd(farClip * 2.90F);

            for (int uIdx = 0; uIdx < RENDER_UNITS.size(); uIdx++) {
                RenderUnit unit = RENDER_UNITS.get(uIdx);

                float distFade = unit.dist3D > 780.0
                        ? Mth.clamp((float) ((MAX_LONG_RANGE_DIST - unit.dist3D) / 170.0), 0.0F, 1.0F)
                        : 1.0F;
                if (distFade <= 0.02F) {
                    continue;
                }

                // Compute projScale & projected coordinates FIRST so frustum culling NEVER drops 400..950m storms!
                float projScale = 1.0F;
                double unitDrawX = unit.relX;
                double unitDrawY = unit.relY;
                double unitDrawZ = unit.relZ;
                float safeTriggerDist = farClip * 0.62F;
                if (unit.dist3D > safeTriggerDist) {
                    projScale = (float) ((farClip * 0.66F) / unit.dist3D);
                    unitDrawX *= projScale;
                    unitDrawY *= projScale;
                    unitDrawZ *= projScale;
                }

                // Post-projection Frustum culling (100% accurate up to 950m even at 4-chunk mobile render distance!)
                double pCenterX = camPos.x + unitDrawX;
                double pCenterY = camPos.y + unitDrawY;
                double pCenterZ = camPos.z + unitDrawZ;
                double pCullR = (Math.max(unit.radius, 64.0F) + 72.0) * projScale;
                double pDown = (unit.tornado != null ? (unit.tornado.scale.height + 24.0) : 125.0) * projScale;
                double pUp = (Math.max(unit.topHeight * 1.45F, 85.0F) + 70.0) * projScale;
                AABB projectedBounds = new AABB(
                        pCenterX - pCullR, pCenterY - pDown, pCenterZ - pCullR,
                        pCenterX + pCullR, pCenterY + pUp, pCenterZ + pCullR
                );
                if (!frustum.isVisible(projectedBounds)) {
                    continue;
                }

                float hazeStart = Math.min(115.0F, terrainFogEnd * 0.85F);
                float hazeEnd = Math.max(hazeStart + 360.0F, 780.0F);
                float aerialHaze = smoothstep(hazeStart, hazeEnd, (float) unit.dist3D) * 0.62F;
                float baseHorizonFade = smoothstep(terrainFogEnd * 0.70F, terrainFogEnd * 1.18F, (float) unit.dist3D);

                if (unit.stage == StormStage.CUMULUS && unit.tornado == null) {
                    renderCumulusStormCell(
                            poseStack, bufferSource, atlasType, unit,
                            (float) unitDrawX, (float) unitDrawY, (float) unitDrawZ,
                            projScale, farClip, skyClock, dayBrightness, distFade,
                            fogR, fogG, fogB, aerialHaze,
                            rx, ry, rz, ux, uy, uz
                    );
                    continue;
                }

                if (unit.stage == StormStage.CUMULONIMBUS && unit.tornado == null) {
                    renderCumulonimbusStormCell(
                            poseStack, bufferSource, rainType, atlasType, unit,
                            (float) unitDrawX, (float) unitDrawY, (float) unitDrawZ,
                            projScale, farClip, skyClock, dayBrightness, distFade,
                            fogR, fogG, fogB, aerialHaze,
                            rx, ry, rz, ux, uy, uz
                    );
                    continue;
                }

                if (unit.stage == StormStage.DISSIPATING && unit.tornado == null) {
                    renderDissipatingStormCell(
                            poseStack, bufferSource, rainType, atlasType, unit,
                            (float) unitDrawX, (float) unitDrawY, (float) unitDrawZ,
                            projScale, farClip, skyClock, dayBrightness, distFade,
                            fogR, fogG, fogB, aerialHaze,
                            rx, ry, rz, ux, uy, uz
                    );
                    continue;
                }

                // === SUPERCELL (with or without Tornado!) ===
                renderSupercellAndTornadoUnit(
                        poseStack, bufferSource, canopyType, rainType, atlasType, funnelType, lightningType,
                        unit, (float) unitDrawX, (float) unitDrawY, (float) unitDrawZ,
                        projScale, farClip, skyClock, dayBrightness, distFade,
                        fogR, fogG, fogB, aerialHaze, baseHorizonFade,
                        rx, ry, rz, ux, uy, uz
                );
            }
        } finally {
            RenderSystem.setShaderFogStart(prevFogStart);
            RenderSystem.setShaderFogEnd(prevFogEnd);
        }
    }

    private static float computeDayBrightness(ClientLevel level) {
        int darken = level.getSkyDarken();
        if (darken <= 0) return 1.0F;
        if (darken >= 10) return 0.24F;
        return Mth.clamp(1.0F - darken * 0.082F, 0.24F, 1.0F);
    }

    /**
     * Collects all active StormCells + Tornadoes (0..950 blocks) into one unified list,
     * pairing each tornado deterministically via synced parentStormId (with proximity fallback).
     */
    private static void collectUnifiedRenderUnits(ClientLevel level, Vec3 camPos, float partialTick, boolean hasNormalSky) {
        RENDER_TORNADOES.clear();
        RENDER_UNITS.clear();
        UNIT_BY_STORM_ID.clear();
        SEEN_IDS.clear();

        List<ClientTornadoTracker.TrackedTornado> trackedTornadoes = ClientTornadoTracker.getActiveTornadoes();
        for (int i = 0; i < trackedTornadoes.size(); i++) {
            ClientTornadoTracker.TrackedTornado tracked = trackedTornadoes.get(i);
            Entity localEntity = level.getEntity(tracked.entityId);

            double tx, ty, tz;
            TornadoScale scale;
            TornadoType type;
            float age;
            float descent;
            float strength;
            float flashBoost;
            int parentStormId;

            if (localEntity instanceof TornadoEntity te && te.isAlive()) {
                tx = Mth.lerp(partialTick, te.xOld, te.getX());
                ty = Mth.lerp(partialTick, te.yOld, te.getY());
                tz = Mth.lerp(partialTick, te.zOld, te.getZ());
                scale = te.getScale();
                type = te.getTornadoType();
                age = te.getSmoothAge(partialTick);
                descent = te.getDescentProgress(partialTick);
                strength = te.getVisualStrength(partialTick);
                flashBoost = te.getFlashTicks() > 0 ? (te.getFlashTicks() / 6.0F) : 0.0F;
                parentStormId = te.getParentStormId();
            } else {
                tx = tracked.getInterpX(partialTick);
                ty = tracked.getInterpY(partialTick);
                tz = tracked.getInterpZ(partialTick);
                scale = tracked.getScale();
                type = tracked.getTornadoType();
                age = tracked.getInterpAge(partialTick);
                descent = tracked.getInterpDescent(partialTick);
                strength = tracked.getInterpVisualStrength(partialTick);
                flashBoost = tracked.flashTicks > 0 ? (tracked.flashTicks / 6.0F) : 0.0F;
                parentStormId = tracked.getParentStormId();
            }

            addRenderTornado(tracked.entityId, parentStormId, tx, ty, tz, camPos, scale, type, age, descent, strength, flashBoost);
            SEEN_IDS.add(tracked.entityId);
        }

        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof TornadoEntity te && te.isAlive() && !SEEN_IDS.contains(te.getId())) {
                double tx = Mth.lerp(partialTick, te.xOld, te.getX());
                double ty = Mth.lerp(partialTick, te.yOld, te.getY());
                double tz = Mth.lerp(partialTick, te.zOld, te.getZ());
                addRenderTornado(
                        te.getId(), te.getParentStormId(), tx, ty, tz, camPos,
                        te.getScale(), te.getTornadoType(),
                        te.getSmoothAge(partialTick), te.getDescentProgress(partialTick),
                        te.getVisualStrength(partialTick),
                        te.getFlashTicks() > 0 ? (te.getFlashTicks() / 6.0F) : 0.0F
                );
            }
        }

        boolean renderCloudCells = hasNormalSky && TornadoPerformance.isCustomCloudsEnabled();
        List<ClientStormTracker.TrackedStorm> storms = ClientStormTracker.getActiveStorms();
        for (int i = 0; i < storms.size(); i++) {
            ClientStormTracker.TrackedStorm s = storms.get(i);
            if (!renderCloudCells && !s.hasTornado()) {
                continue;
            }
            double sx = s.getInterpX(partialTick);
            double sy = s.getInterpY(partialTick);
            double sz = s.getInterpZ(partialTick);
            double relX = sx - camPos.x;
            double relY = sy - camPos.y;
            double relZ = sz - camPos.z;
            double dist3D = Math.sqrt(relX * relX + relY * relY + relZ * relZ);
            if (dist3D > MAX_LONG_RANGE_DIST) {
                continue;
            }

            RenderUnit unit = new RenderUnit();
            unit.storm = s;
            unit.worldX = sx;
            unit.worldY = sy;
            unit.worldZ = sz;
            unit.relX = relX;
            unit.relY = relY;
            unit.relZ = relZ;
            unit.dist3D = dist3D;
            unit.radius = Math.max(24.0F, s.getInterpRadius(partialTick));
            unit.topHeight = Math.max(14.0F, s.getInterpTopHeight(partialTick));
            unit.stage = s.getStage();
            unit.stageProgress = s.getInterpStageProgress(partialTick);
            unit.intensity = Mth.clamp(s.getInterpIntensity(partialTick), 0.02F, 1.0F);
            unit.mesoStrength = Mth.clamp(s.getInterpMesocycloneStrength(partialTick), 0.0F, 1.0F);
            unit.rainIntensity = Mth.clamp(s.getInterpRainIntensity(partialTick), 0.0F, 1.0F);
            unit.moveDirX = s.getMoveDirX();
            unit.moveDirZ = s.getMoveDirZ();
            unit.rotationAngle = s.getInterpRotationAngle(partialTick);

            RENDER_UNITS.add(unit);
            UNIT_BY_STORM_ID.put(s.id, unit);
        }

        for (int i = 0; i < RENDER_TORNADOES.size(); i++) {
            RenderTornado rt = RENDER_TORNADOES.get(i);
            RenderUnit matched = null;

            if (rt.parentStormId >= 0) {
                RenderUnit byId = UNIT_BY_STORM_ID.get(rt.parentStormId);
                if (byId != null && byId.tornado == null) {
                    matched = byId;
                }
            }
            if (matched == null) {
                double bestD2 = 52.0 * 52.0;
                for (int u = 0; u < RENDER_UNITS.size(); u++) {
                    RenderUnit cand = RENDER_UNITS.get(u);
                    if (cand.tornado != null) continue;
                    if (cand.stage != StormStage.SUPERCELL && !cand.storm.hasTornado()) continue;
                    double dx = cand.worldX - rt.worldX;
                    double dz = cand.worldZ - rt.worldZ;
                    double d2 = dx * dx + dz * dz;
                    if (d2 < bestD2) {
                        bestD2 = d2;
                        matched = cand;
                    }
                }
            }

            if (matched != null) {
                matched.tornado = rt;
                rt.pairedWithStorm = true;
                matched.worldX = rt.worldX;
                matched.worldZ = rt.worldZ;
                matched.worldY = rt.worldY + rt.scale.height;
                matched.relX = matched.worldX - camPos.x;
                matched.relY = matched.worldY - camPos.y;
                matched.relZ = matched.worldZ - camPos.z;
                matched.dist3D = rt.dist3D;
                matched.stage = StormStage.SUPERCELL;
                matched.mesoStrength = Math.max(matched.mesoStrength, 0.70F + rt.scale.level * 0.055F);
                matched.radius = Math.max(matched.radius, SUPERCELL_RADII[rt.scale.level] * (0.55F + 0.45F * rt.strength));
            } else {
                RenderUnit fallback = new RenderUnit();
                fallback.tornado = rt;
                fallback.worldX = rt.worldX;
                fallback.worldY = rt.worldY + rt.scale.height;
                fallback.worldZ = rt.worldZ;
                fallback.relX = rt.relX;
                fallback.relY = rt.relY + rt.scale.height;
                fallback.relZ = rt.relZ;
                fallback.dist3D = rt.dist3D;
                fallback.radius = SUPERCELL_RADII[rt.scale.level] * (0.52F + 0.48F * rt.strength);
                fallback.topHeight = 68.0F + rt.scale.level * 12.0F;
                fallback.stage = StormStage.SUPERCELL;
                fallback.stageProgress = 0.5F;
                fallback.intensity = Mth.clamp(0.75F + rt.scale.level * 0.05F, 0.70F, 1.0F);
                fallback.mesoStrength = Mth.clamp(0.70F + rt.scale.level * 0.06F, 0.70F, 1.0F);
                fallback.rainIntensity = Mth.clamp(0.58F + rt.scale.level * 0.07F, 0.55F, 0.95F);
                fallback.moveDirX = 0.80F;
                fallback.moveDirZ = 0.60F;
                fallback.rotationAngle = rt.animTime * (0.004F + rt.scale.level * 0.0012F);
                RENDER_UNITS.add(fallback);
            }
        }
    }

    private static void addRenderTornado(int id, int parentStormId, double tx, double ty, double tz, Vec3 camPos,
                                         TornadoScale scale, TornadoType type,
                                         float age, float descentProgress, float strength, float flashBoost) {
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
        rt.parentStormId = parentStormId;
        rt.worldX = tx;
        rt.worldY = ty;
        rt.worldZ = tz;
        rt.relX = relX;
        rt.relY = relY;
        rt.relZ = relZ;
        rt.dist3D = dist3D;
        rt.scale = scale;
        rt.type = type != null ? type : TornadoType.CONE;
        rt.age = age;
        rt.descentProgress = Mth.clamp(descentProgress, 0.0F, 1.0F);
        rt.animTime = age + ((id * 37) & 511);
        rt.strength = strength;
        rt.flashBoost = flashBoost;
        RENDER_TORNADOES.add(rt);
    }

    // =========================================================================
    // STAGE 1 CLOUD: CUMULUS (Photo 1 — cohesive bright white cauliflower bank on flat LCL base!)
    // =========================================================================
    private static void renderCumulusStormCell(PoseStack poseStack, MultiBufferSource.BufferSource bufferSource,
                                               RenderType atlasType, RenderUnit unit,
                                               float cx, float cy, float cz,
                                               float projScale, float farClip, float skyClock,
                                               float dayBrightness, float distFade,
                                               float fogR, float fogG, float fogB, float aerialHaze,
                                               float rx, float ry, float rz, float ux, float uy, float uz) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        boolean distantLod = unit.dist3D > 300.0;
        int baseCount = distantLod ? 7 : switch (quality) {
            case LOW -> 9;
            case MEDIUM -> 14;
            case HIGH -> 18;
        };
        int crownCount = distantLod ? 6 : switch (quality) {
            case LOW -> 8;
            case MEDIUM -> 13;
            case HIGH -> 18;
        };

        float rad = unit.radius * projScale;
        float topH = Math.max(unit.topHeight * 1.25F, unit.radius * 0.72F) * projScale;
        float maxSafeDist = farClip * 0.86F;
        int seedOff = (unit.storm != null ? unit.storm.id * 53 : 17) & 1023;
        float lifeFade = smoothstep(0.0F, 0.14F, unit.intensity) * distFade;
        float cellHaze = Mth.clamp(aerialHaze * 0.65F, 0.0F, 0.52F);

        STORM_POOL.reset();
        BACK_PUFFS.clear();

        // 1. Cohesive flat LCL base — tightly overlapping horizontal cumulus puffs at IDENTICAL base altitude
        //    Shaded airy pale daylight silver-blue (NEVER dark gray pancakes!)
        for (int i = 0; i < baseCount; i++) {
            int sIdx = (seedOff + i * 13) & 1023;
            float ang = (i / (float) baseCount) * Mth.TWO_PI + SEED_A[sIdx] * 0.45F;
            float rFrac = i == 0 ? 0.0F : (0.20F + SEED_B[sIdx] * 0.52F);

            float px = cx + Mth.cos(ang) * rad * rFrac;
            float py = cy + (SEED_C[sIdx] - 0.5F) * 1.1F * projScale; // razor-consistent flat LCL base!
            float pz = cz + Mth.sin(ang) * rad * rFrac;

            // Plump generous overlap fuses all base puffs into ONE seamless fluffy cloud bank!
            float pw = rad * (0.50F + SEED_D[sIdx] * 0.22F);
            float ph = pw * (0.64F + SEED_A[sIdx] * 0.12F);

            float sideSun = 0.94F + 0.08F * (Mth.cos(ang) * 0.68F + Mth.sin(ang) * 0.73F);
            float cr = Mth.lerp(cellHaze, Mth.clamp(dayBrightness * 0.91F * sideSun, 0.22F, 1.0F), fogR);
            float cg = Mth.lerp(cellHaze, Mth.clamp(dayBrightness * 0.94F * sideSun, 0.24F, 1.0F), fogG);
            float cb = Mth.lerp(cellHaze, Mth.clamp(dayBrightness * 0.99F * sideSun, 0.28F, 1.0F), fogB);
            float alpha = Mth.clamp(0.88F * lifeFade, 0.04F, 0.92F);

            addSafeSingleListPuff(BACK_PUFFS, px, py, pz, pw, ph, maxSafeDist,
                    (SEED_D[sIdx] - 0.5F) * 0.10F, cr, cg, cb, alpha,
                    (i % 3 == 0) ? QUAD_SHELF : QUAD_CUMULUS, (sIdx & 1) == 0);
        }

        // 2. Gleaming pure snow-white billowing cauliflower dome rising smoothly out of the flat base!
        for (int i = 0; i < crownCount; i++) {
            int sIdx = (seedOff + 211 + i * 19) & 1023;
            float t = (i + 0.5F) / (float) crownCount;
            float hFrac = 0.16F + t * 0.72F;
            float ang = i * 2.39996F + SEED_A[sIdx] * 0.5F;
            float rFrac = (1.0F - hFrac * 0.62F) * (0.08F + SEED_B[sIdx] * 0.44F);

            float billow = Mth.sin(skyClock * 0.010F + sIdx) * 1.1F * projScale;
            float px = cx + Mth.cos(ang) * rad * rFrac;
            float py = cy + topH * hFrac + billow;
            float pz = cz + Mth.sin(ang) * rad * rFrac;

            // Plump rounded cauliflower domes (aspect ~0.78..0.95 -> NEVER flat discs!)
            float pw = rad * (0.42F + (1.0F - hFrac * 0.36F) * 0.22F) * (0.86F + SEED_D[sIdx] * 0.26F);
            float ph = pw * (0.76F + hFrac * 0.16F);

            float cr = Mth.lerp(cellHaze * 0.75F, Mth.clamp(dayBrightness * 1.00F, 0.26F, 1.0F), fogR);
            float cg = Mth.lerp(cellHaze * 0.75F, Mth.clamp(dayBrightness * 1.00F, 0.27F, 1.0F), fogG);
            float cb = Mth.lerp(cellHaze * 0.75F, Mth.clamp(dayBrightness * 1.01F, 0.30F, 1.0F), fogB);
            float alpha = Mth.clamp((0.90F - hFrac * 0.08F) * lifeFade, 0.04F, 0.92F);

            addSafeSingleListPuff(BACK_PUFFS, px, py, pz, pw, ph, maxSafeDist,
                    (SEED_B[sIdx] - 0.5F) * 0.22F, cr, cg, cb, alpha,
                    (hFrac > 0.46F) ? QUAD_TURRET : QUAD_CUMULUS, (sIdx & 1) == 0);
        }

        if (!BACK_PUFFS.isEmpty()) {
            BACK_PUFFS.sort(BACK_TO_FRONT);
            drawPuffList(poseStack, bufferSource, atlasType, BACK_PUFFS, rx, ry, rz, ux, uy, uz);
            bufferSource.endBatch(atlasType);
        }
    }

    // =========================================================================
    // STAGE 2 CLOUD: CUMULONIMBUS (Photo 2 — brooding flat base + TALL tower + GRAND ANVIL + soft rain curtain!)
    // =========================================================================
    private static void renderCumulonimbusStormCell(PoseStack poseStack, MultiBufferSource.BufferSource bufferSource,
                                                    RenderType rainType, RenderType atlasType,
                                                    RenderUnit unit, float cx, float cy, float cz,
                                                    float projScale, float farClip, float skyClock,
                                                    float dayBrightness, float distFade,
                                                    float fogR, float fogG, float fogB, float aerialHaze,
                                                    float rx, float ry, float rz, float ux, float uy, float uz) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        boolean distantLod = unit.dist3D > 280.0;
        float rad = unit.radius * projScale;
        // Guarantee a dramatic, unmistakable towering Cumulonimbus silhouette from the moment it forms!
        float topH = Math.max(unit.topHeight * 1.42F, unit.radius * 1.24F) * projScale;
        float maxSafeDist = farClip * 0.86F;
        int seedOff = (unit.storm != null ? unit.storm.id * 71 : 31) & 1023;

        // 1. Ultra-soft feathered billboard Rain Curtain descending from the brooding base (ZERO hard cone edges!)
        if (unit.rainIntensity > 0.06F) {
            renderSoftRainCurtain(
                    poseStack, bufferSource, rainType,
                    cx + unit.moveDirX * rad * 0.10F, cy + 4.0F * projScale, cz + unit.moveDirZ * rad * 0.10F,
                    rad * 0.64F, 118.0F * projScale, maxSafeDist,
                    unit.rainIntensity * distFade, skyClock, dayBrightness,
                    fogR, fogG, fogB, aerialHaze, distantLod
            );
            bufferSource.endBatch(rainType);
        }

        STORM_POOL.reset();
        BACK_PUFFS.clear();

        int basePuffs = distantLod ? 9 : (quality == TornadoPerformance.Quality.LOW ? 12 : (quality == TornadoPerformance.Quality.MEDIUM ? 16 : 22));
        int towerPuffs = distantLod ? 10 : (quality == TornadoPerformance.Quality.LOW ? 14 : (quality == TornadoPerformance.Quality.MEDIUM ? 20 : 26));
        int anvilPuffs = distantLod ? 10 : (quality == TornadoPerformance.Quality.LOW ? 14 : (quality == TornadoPerformance.Quality.MEDIUM ? 20 : 26));

        // 2. Cohesive dark-slate flat storm base (tightly packed at identical LCL altitude -> ZERO smoky halo, ZERO pancake stack!)
        for (int i = 0; i < basePuffs; i++) {
            int sIdx = (seedOff + i * 17) & 1023;
            float ang = (i / (float) basePuffs) * Mth.TWO_PI + unit.rotationAngle * 0.25F + SEED_A[sIdx] * 0.40F;
            float rFrac = i < 2 ? (i * 0.14F) : (0.24F + SEED_B[sIdx] * 0.62F);
            float px = cx + Mth.cos(ang) * rad * rFrac;
            float py = cy + (SEED_C[sIdx] - 0.5F) * 2.2F * projScale;
            float pz = cz + Mth.sin(ang) * rad * rFrac;

            float pw = rad * (0.48F + SEED_D[sIdx] * 0.22F);
            float ph = pw * 0.56F;
            float shade = (0.66F + 0.14F * rFrac) * dayBrightness;
            float cr = Mth.lerp(aerialHaze * 0.80F, Mth.clamp(shade * 0.92F, 0.18F, 1.0F), fogR);
            float cg = Mth.lerp(aerialHaze * 0.80F, Mth.clamp(shade * 0.96F, 0.20F, 1.0F), fogG);
            float cb = Mth.lerp(aerialHaze * 0.80F, Mth.clamp(shade * 1.04F, 0.24F, 1.0F), fogB);

            addSafeSingleListPuff(BACK_PUFFS, px, py, pz, pw, ph, maxSafeDist,
                    (SEED_A[sIdx] - 0.5F) * 0.14F, cr, cg, cb, 0.92F * distFade,
                    (i % 2 == 0) ? QUAD_SHELF : QUAD_CUMULUS, (sIdx & 1) == 0);
        }

        // 3. Majestic tall convective updraft tower climbing continuously from the storm base up to the anvil!
        for (int i = 0; i < towerPuffs; i++) {
            int sIdx = (seedOff + 313 + i * 23) & 1023;
            float hFrac = 0.10F + (i / (float) Math.max(1, towerPuffs - 1)) * 0.74F;
            float ang = i * 2.39996F + unit.rotationAngle * 0.35F;
            // Tight waist in the middle, flaring smoothly at base and into anvil!
            float waist = 0.34F - 0.12F * Mth.sin(hFrac * Mth.PI);
            float rFrac = (0.06F + SEED_B[sIdx] * waist);

            float px = cx + Mth.cos(ang) * rad * rFrac;
            float py = cy + topH * hFrac;
            float pz = cz + Mth.sin(ang) * rad * rFrac;

            float pw = rad * (0.38F + SEED_C[sIdx] * 0.16F);
            float ph = pw * 0.86F;
            // Brightens cleanly from moody storm base (0.76) up to gleaming sunlit pure white (1.00)!
            float bright = Mth.lerp(hFrac, 0.76F, 1.02F) * dayBrightness;
            float cr = Mth.lerp(aerialHaze * 0.72F, Mth.clamp(bright * 0.97F, 0.22F, 1.0F), fogR);
            float cg = Mth.lerp(aerialHaze * 0.72F, Mth.clamp(bright * 0.99F, 0.23F, 1.0F), fogG);
            float cb = Mth.lerp(aerialHaze * 0.72F, Mth.clamp(bright * 1.02F, 0.26F, 1.0F), fogB);

            addSafeSingleListPuff(BACK_PUFFS, px, py, pz, pw, ph, maxSafeDist,
                    (SEED_D[sIdx] - 0.5F) * 0.22F, cr, cg, cb, 0.90F * distFade, QUAD_TURRET, (sIdx & 1) == 0);
        }

        // 4. Grand wide spreading bright-white Anvil Crown (ALWAYS clearly visible on Cumulonimbus!)
        float anvilSpan = Mth.lerp(unit.stageProgress, 0.78F, 1.25F);
        for (int i = 0; i < anvilPuffs; i++) {
            int sIdx = (seedOff + 619 + i * 29) & 1023;
            float ang = (i / (float) anvilPuffs) * Mth.TWO_PI + SEED_A[sIdx] * 0.35F;
            float rFrac = (i < 3 ? (0.14F * i) : (0.32F + SEED_B[sIdx] * 1.02F)) * anvilSpan;

            float px = cx + Mth.cos(ang) * rad * rFrac + unit.moveDirX * rad * 0.38F * anvilSpan;
            float py = cy + topH * (0.84F + (SEED_C[sIdx] - 0.35F) * 0.12F);
            float pz = cz + Mth.sin(ang) * rad * rFrac + unit.moveDirZ * rad * 0.38F * anvilSpan;

            float pw = rad * (0.44F + SEED_D[sIdx] * 0.22F) * (0.82F + 0.25F * anvilSpan);
            float ph = pw * 0.44F;
            float bright = Mth.clamp(dayBrightness * 1.02F, 0.26F, 1.0F);
            float cr = Mth.lerp(aerialHaze * 0.68F, Mth.clamp(bright * 0.98F, 0.0F, 1.0F), fogR);
            float cg = Mth.lerp(aerialHaze * 0.68F, Mth.clamp(bright * 0.99F, 0.0F, 1.0F), fogG);
            float cb = Mth.lerp(aerialHaze * 0.68F, Mth.clamp(bright * 1.02F, 0.0F, 1.0F), fogB);

            addSafeSingleListPuff(BACK_PUFFS, px, py, pz, pw, ph, maxSafeDist,
                    (SEED_A[sIdx] - 0.5F) * 0.14F, cr, cg, cb, 0.88F * distFade,
                    (i % 3 == 0) ? QUAD_CUMULUS : QUAD_SHELF, (sIdx & 1) == 0);
        }

        if (!BACK_PUFFS.isEmpty()) {
            BACK_PUFFS.sort(BACK_TO_FRONT);
            drawPuffList(poseStack, bufferSource, atlasType, BACK_PUFFS, rx, ry, rz, ux, uy, uz);
            bufferSource.endBatch(atlasType);
        }
    }

    // =========================================================================
    // STAGE 4 CLOUD: DISSIPATING
    // =========================================================================
    private static void renderDissipatingStormCell(PoseStack poseStack, MultiBufferSource.BufferSource bufferSource,
                                                   RenderType rainType, RenderType atlasType,
                                                   RenderUnit unit, float cx, float cy, float cz,
                                                   float projScale, float farClip, float skyClock,
                                                   float dayBrightness, float distFade,
                                                   float fogR, float fogG, float fogB, float aerialHaze,
                                                   float rx, float ry, float rz, float ux, float uy, float uz) {
        float fade = Mth.clamp((1.0F - unit.stageProgress) * distFade, 0.0F, 1.0F);
        if (fade <= 0.03F) return;

        float rad = unit.radius * projScale;
        float topH = unit.topHeight * projScale;
        float maxSafeDist = farClip * 0.86F;
        int seedOff = (unit.storm != null ? unit.storm.id * 43 : 11) & 1023;

        if (unit.rainIntensity > 0.10F) {
            renderSoftRainCurtain(
                    poseStack, bufferSource, rainType,
                    cx, cy + 2.0F * projScale, cz,
                    rad * 0.50F, 95.0F * projScale, maxSafeDist,
                    unit.rainIntensity * fade * 0.60F, skyClock, dayBrightness,
                    fogR, fogG, fogB, aerialHaze, true
            );
            bufferSource.endBatch(rainType);
        }

        STORM_POOL.reset();
        BACK_PUFFS.clear();

        int count = TornadoPerformance.getQuality() == TornadoPerformance.Quality.LOW ? 8 : 13;
        for (int i = 0; i < count; i++) {
            int sIdx = (seedOff + i * 29) & 1023;
            float ang = (i / (float) count) * Mth.TWO_PI + SEED_A[sIdx] * 0.8F;
            float rFrac = 0.15F + SEED_B[sIdx] * 0.90F;
            float px = cx + Mth.cos(ang) * rad * rFrac;
            float py = cy + SEED_C[sIdx] * topH;
            float pz = cz + Mth.sin(ang) * rad * rFrac;

            float pw = rad * (0.42F + SEED_D[sIdx] * 0.22F);
            float ph = pw * 0.54F;
            float lum = Mth.lerp(unit.stageProgress, 0.78F, 0.97F) * dayBrightness;
            float cr = Mth.lerp(aerialHaze * 0.78F, Mth.clamp(lum * 0.96F, 0.22F, 1.0F), fogR);
            float cg = Mth.lerp(aerialHaze * 0.78F, Mth.clamp(lum * 0.98F, 0.24F, 1.0F), fogG);
            float cb = Mth.lerp(aerialHaze * 0.78F, Mth.clamp(lum * 1.02F, 0.27F, 1.0F), fogB);

            addSafeSingleListPuff(BACK_PUFFS, px, py, pz, pw, ph, maxSafeDist,
                    (SEED_A[sIdx] - 0.5F) * 0.25F, cr, cg, cb, 0.66F * fade,
                    (i % 2 == 0) ? QUAD_SHELF : QUAD_CUMULUS, (sIdx & 1) == 0);
        }

        if (!BACK_PUFFS.isEmpty()) {
            BACK_PUFFS.sort(BACK_TO_FRONT);
            drawPuffList(poseStack, bufferSource, atlasType, BACK_PUFFS, rx, ry, rz, ux, uy, uz);
            bufferSource.endBatch(atlasType);
        }
    }

    // =========================================================================
    // STAGE 3: SUPERCELL + CAMERA-ORDERED MESOCYCLONE DOME + OPTIONAL TORNADO
    // =========================================================================
    private static void renderSupercellAndTornadoUnit(PoseStack poseStack, MultiBufferSource.BufferSource bufferSource,
                                                      RenderType canopyType, RenderType rainType, RenderType atlasType,
                                                      RenderType funnelType, RenderType lightningType,
                                                      RenderUnit unit, float cloudDrawX, float cloudDrawY, float cloudDrawZ,
                                                      float projScale, float farClip, float skyClock,
                                                      float dayBrightness, float distFade,
                                                      float fogR, float fogG, float fogB,
                                                      float aerialHaze, float baseHorizonFade,
                                                      float rx, float ry, float rz, float ux, float uy, float uz) {
        RenderTornado rt = unit.tornado;
        TornadoScale tornadoScale = rt != null ? rt.scale : null;
        int effLevel = tornadoScale != null ? tornadoScale.level : Math.max(2, Math.round(unit.mesoStrength * 4.5F));
        float strength = rt != null ? (rt.strength * distFade) : (Mth.clamp(0.45F + unit.intensity * 0.55F, 0.10F, 1.0F) * distFade);
        if (strength <= 0.02F) return;

        boolean distantLod = unit.dist3D > 260.0;

        float tornadoDrawX = rt != null ? (float) (rt.relX * projScale) : cloudDrawX;
        float tornadoDrawY = rt != null ? (float) (rt.relY * projScale) : (cloudDrawY - 68.0F * projScale);
        float tornadoDrawZ = rt != null ? (float) (rt.relZ * projScale) : cloudDrawZ;

        float animTime = rt != null ? rt.animTime : (skyClock + (unit.storm != null ? (unit.storm.id * 41 & 511) : 0));
        int entitySeed = rt != null ? rt.entityId : (unit.storm != null ? unit.storm.id : 7);

        float intraPulse = computeIntraCloudPulse(effLevel, unit.mesoStrength, animTime, entitySeed);
        float flashBoost = rt != null ? Math.max(rt.flashBoost, intraPulse) : intraPulse;

        int activeBoltCount = 0;
        if ((effLevel >= 3 || unit.mesoStrength > 0.62F) && flashBoost > 0.22F) {
            activeBoltCount = buildIntraCloudBolts(
                    effLevel, cloudDrawX, cloudDrawY, cloudDrawZ,
                    projScale, animTime, flashBoost, entitySeed
            );
        }

        double horizLen = Math.hypot(tornadoDrawX, tornadoDrawZ);
        float axDirX = horizLen > 0.001 ? (float) (tornadoDrawX / horizLen) : 0.0F;
        float axDirZ = horizLen > 0.001 ? (float) (tornadoDrawZ / horizLen) : 1.0F;

        STORM_POOL.reset();
        BACK_PUFFS.clear();
        FRONT_PUFFS.clear();

        collectSupercellPuffs(
                unit, effLevel, cloudDrawX, cloudDrawY, cloudDrawZ, projScale, farClip,
                axDirX, axDirZ, animTime, strength, dayBrightness,
                activeBoltCount, fogR, fogG, fogB, aerialHaze, distantLod
        );

        if (rt != null) {
            collectFunnelCondensationPuffs(
                    rt.scale, rt.type, tornadoDrawX, tornadoDrawY, tornadoDrawZ, projScale,
                    axDirX, axDirZ, rt.descentProgress, rt.animTime, strength,
                    flashBoost, fogR, fogG, fogB, aerialHaze, baseHorizonFade
            );

            collectGroundDustCloudPuffs(
                    rt.scale, rt.type, tornadoDrawX, tornadoDrawY, tornadoDrawZ, projScale,
                    axDirX, axDirZ, rt.descentProgress, rt.animTime, strength,
                    flashBoost, fogR, fogG, fogB, aerialHaze, baseHorizonFade
            );
        }

        // === PASS 0A: Ultra-Soft Forward-Flank Downdraft Rain Curtain (Photo 2 — ZERO hard edges!) ===
        if (unit.rainIntensity > 0.12F) {
            float rainRad = unit.radius * projScale;
            float offsetDist = rainRad * (rt != null ? 0.48F : 0.34F);
            float rainX = cloudDrawX + unit.moveDirX * offsetDist;
            float rainZ = cloudDrawZ + unit.moveDirZ * offsetDist;
            float shaftHeight = (rt != null ? (rt.scale.height + 16.0F) : 122.0F) * projScale;
            renderSoftRainCurtain(
                    poseStack, bufferSource, rainType,
                    rainX, cloudDrawY + 8.0F * projScale, rainZ,
                    rainRad * 0.50F, shaftHeight, farClip * 0.86F,
                    unit.rainIntensity * strength * 0.90F, skyClock, dayBrightness,
                    fogR, fogG, fogB, aerialHaze, distantLod
            );
            bufferSource.endBatch(rainType);
        }

        // === PASS 0B: 100% Solid Striated Mothership Canopy + Camera-Ordered Mesocyclone Dome ===
        renderSolidSupercellCanopy(
                poseStack, bufferSource, canopyType, unit, effLevel,
                cloudDrawX, cloudDrawY, cloudDrawZ, projScale, farClip,
                animTime, strength, dayBrightness, activeBoltCount,
                fogR, fogG, fogB, aerialHaze, distantLod
        );
        bufferSource.endBatch(canopyType);

        // === PASS A: Back half of wall cloud, supercell relief puffs, condensation veil & ground dust ===
        if (!BACK_PUFFS.isEmpty()) {
            BACK_PUFFS.sort(BACK_TO_FRONT);
            drawPuffList(poseStack, bufferSource, atlasType, BACK_PUFFS, rx, ry, rz, ux, uy, uz);
            bufferSource.endBatch(atlasType);
        }

        // === PASS B: Unified Backface-Culled Funnel (All 5 Morphologies + Smooth 8s Descent!) ===
        if (rt != null) {
            poseStack.pushPose();
            poseStack.translate(tornadoDrawX, tornadoDrawY, tornadoDrawZ);
            if (projScale < 0.999F) {
                poseStack.scale(projScale, projScale, projScale);
            }
            TornadoRenderer.renderUnifiedFunnel(
                    poseStack, bufferSource, rt.scale, rt.type,
                    rt.descentProgress, rt.animTime, strength, flashBoost * 0.45F,
                    fogR, fogG, fogB, aerialHaze, baseHorizonFade,
                    rt.dist3D > 160.0
            );
            poseStack.popPose();
            bufferSource.endBatch(funnelType);
        }

        // === PASS C: Front half of wall cloud collar, mesocyclone billows, condensation veil & ground dust ===
        if (!FRONT_PUFFS.isEmpty()) {
            FRONT_PUFFS.sort(BACK_TO_FRONT);
            drawPuffList(poseStack, bufferSource, atlasType, FRONT_PUFFS, rx, ry, rz, ux, uy, uz);
            bufferSource.endBatch(atlasType);
        }

        // === PASS D: 3-Layer Radiant Glowing Branching Additive Lightning Bolts ===
        if (activeBoltCount > 0) {
            renderActiveBolts(poseStack, bufferSource, lightningType, activeBoltCount, projScale, (float) unit.dist3D, rx, ry, rz, aerialHaze);
            bufferSource.endBatch(lightningType);
        }
    }

    /**
     * Ultra-soft diffuse Rain Shaft built from 3-5 staggered horizontally-billboarded vertical rain curtains
     * using our 4-edge-feathered rain_shaft.png -> ZERO straight cone lines (Photo 2!) and 20x lower overdraw!
     */
    private static void renderSoftRainCurtain(PoseStack poseStack, MultiBufferSource bufferSource, RenderType rainType,
                                              float topX, float topY, float topZ,
                                              float radius, float height, float maxSafeDist,
                                              float intensity, float skyClock, float dayBrightness,
                                              float fogR, float fogG, float fogB, float aerialHaze,
                                              boolean distantLod) {
        if (intensity <= 0.04F || radius <= 2.0F) return;

        // Horizontal vector perpendicular to camera-to-curtain direction (cylindrical Y-axis billboard!)
        float horizLen = Mth.sqrt(topX * topX + topZ * topZ);
        float sideX = horizLen > 0.01F ? (-topZ / horizLen) : 1.0F;
        float sideZ = horizLen > 0.01F ? (topX / horizLen) : 0.0F;
        float fwdX = horizLen > 0.01F ? (topX / horizLen) : 0.0F;
        float fwdZ = horizLen > 0.01F ? (topZ / horizLen) : 1.0F;

        int stripCount = distantLod ? 3 : 5;

        VertexConsumer consumer = bufferSource.getBuffer(rainType);
        poseStack.pushPose();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        float lum = Mth.clamp(dayBrightness * 0.66F, 0.22F, 0.78F);
        float baseR = lum * 0.90F;
        float baseG = lum * 0.95F;
        float baseB = lum * 1.05F;
        float haze = Mth.clamp(aerialHaze * 1.06F, 0.0F, 0.78F);

        for (int i = 0; i < stripCount; i++) {
            float frac = stripCount == 1 ? 0.0F : ((i / (float) (stripCount - 1)) * 2.0F - 1.0F);
            float depthOff = ((i % 2 == 0) ? 1.0F : -1.0F) * radius * 0.24F;
            float latOff = frac * radius * 0.56F;

            float cx = topX + sideX * latOff + fwdX * depthOff;
            float cz = topZ + sideZ * latOff + fwdZ * depthOff;
            float stripHalfW = radius * (0.68F - Math.abs(frac) * 0.14F);
            float botHalfW = stripHalfW * 1.24F; // Gentle organic downdraft spread near ground
            float slantX = sideX * radius * 0.08F;
            float slantZ = sideZ * radius * 0.08F;

            // Gentle alpha bell across strips so center of rain shaft is denser and flanks dissolve seamlessly!
            float stripAlpha = Mth.clamp((0.36F - Math.abs(frac) * 0.14F) * intensity, 0.03F, 0.42F);

            // Subtle rain shimmer without breaking the top/bottom feathered texture fade
            float uFlip = (i & 1) == 0 ? 0.0F : 1.0F;
            float u0 = uFlip;
            float u1 = 1.0F - uFlip;

            float yTop = topY + (i % 2) * 3.0F;
            float yBot = topY - height;

            emitProjectedCanopyVertex(consumer, mat, normalMat,
                    cx - sideX * stripHalfW, yTop, cz - sideZ * stripHalfW, maxSafeDist,
                    baseR, baseG, baseB, stripAlpha, fogR, fogG, fogB, haze, u0, 0.0F);
            emitProjectedCanopyVertex(consumer, mat, normalMat,
                    cx + sideX * stripHalfW, yTop, cz + sideZ * stripHalfW, maxSafeDist,
                    baseR, baseG, baseB, stripAlpha, fogR, fogG, fogB, haze, u1, 0.0F);
            emitProjectedCanopyVertex(consumer, mat, normalMat,
                    cx + slantX + sideX * botHalfW, yBot, cz + slantZ + sideZ * botHalfW, maxSafeDist,
                    baseR, baseG, baseB, stripAlpha * 0.85F, fogR, fogG, fogB, haze, u1, 1.0F);
            emitProjectedCanopyVertex(consumer, mat, normalMat,
                    cx + slantX - sideX * botHalfW, yBot, cz + slantZ - sideZ * botHalfW, maxSafeDist,
                    baseR, baseG, baseB, stripAlpha * 0.85F, fogR, fogG, fogB, haze, u0, 1.0F);
        }

        poseStack.popPose();
    }

    /**
     * Renders the 100% SOLID sculpted Mothership supercell canopy + Overshooting Mesocyclone Dome,
     * STRICTLY ORDERED BY CAMERA ALTITUDE (`centerY > -15F`: Dome -> Crown -> Dark Base; else Base -> Crown -> Dome)
     * so the bright Mesocyclone Dome NEVER bleeds through the dark supercell belly when viewed from the ground!
     */
    private static void renderSolidSupercellCanopy(PoseStack poseStack, MultiBufferSource bufferSource,
                                                   RenderType canopyType, RenderUnit unit, int effLevel,
                                                   float centerX, float centerY, float centerZ,
                                                   float projScale, float farClip,
                                                   float animTime, float strength, float dayBrightness,
                                                   int activeBoltCount,
                                                   float fogR, float fogG, float fogB, float aerialHaze,
                                                   boolean distantLod) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int segs = distantLod ? 16 : switch (quality) {
            case LOW -> 20;
            case MEDIUM -> 28;
            case HIGH -> 36;
        };

        float maxRadius = unit.radius * projScale;
        float yScale = (0.82F + effLevel * 0.14F) * projScale;
        float spin = unit.rotationAngle * 0.48F + animTime * (0.0014F + effLevel * 0.0005F);
        float maxSafeDist = farClip * 0.86F;

        float darkCore = switch (effLevel) {
            case 0 -> 0.84F;
            case 1 -> 0.74F;
            case 2 -> 0.64F;
            case 3 -> 0.56F;
            case 4 -> 0.49F;
            default -> 0.44F;
        };
        float litScale = darkCore * (0.48F + 0.52F * dayBrightness);
        float baseR = Mth.clamp(litScale * 0.93F, 0.20F, 0.96F);
        float baseG = Mth.clamp(litScale * 0.97F, 0.22F, 0.98F);
        float baseB = Mth.clamp(litScale * 1.05F, 0.26F, 1.00F);

        float glowRadSq = (72.0F + effLevel * 18.0F) * projScale;
        glowRadSq *= glowRadSq;

        float offX = unit.tornado != null
                ? TornadoRenderer.getFunnelOffsetX(unit.tornado.scale, unit.tornado.type, 0.90F, animTime) * projScale
                : 0.0F;
        float offZ = unit.tornado != null
                ? TornadoRenderer.getFunnelOffsetZ(unit.tornado.scale, unit.tornado.type, 0.90F, animTime) * projScale
                : 0.0F;

        VertexConsumer consumer = bufferSource.getBuffer(canopyType);
        poseStack.pushPose();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        Matrix3f normalMat = pose.normal();

        // Camera below storm base -> draw farthest/highest layers FIRST (Dome -> Crown -> Dark Base)
        // so bright overshooting dome rises above from the side/horizon but NEVER bleeds through the belly!
        boolean cameraBelow = centerY > -15.0F * projScale;
        int[] layerOrder = cameraBelow ? new int[]{2, 0, 1} : new int[]{1, 0, 2};

        for (int passIdx = 0; passIdx < layerOrder.length; passIdx++) {
            int layer = layerOrder[passIdx];

            if (layer == 2) {
                if (unit.mesoStrength <= 0.22F) continue;
                float mesoElevation = (20.0F + unit.mesoStrength * 44.0F) * projScale;
                float domeBaseY = CANOPY_Y_CROWN[1] * yScale - 2.0F * projScale;
                float mesoSpin = spin * 1.65F;
                float domeHaze = Mth.clamp(aerialHaze * 0.68F, 0.0F, 0.70F);
                int domeSegs = Math.max(12, segs / 2);

                for (int ring = 0; ring < MESO_DOME_R.length - 1; ring++) {
                    float rF0 = MESO_DOME_R[ring];
                    float rF1 = MESO_DOME_R[ring + 1];
                    float y0 = domeBaseY + MESO_DOME_Y[ring] * mesoElevation;
                    float y1 = domeBaseY + MESO_DOME_Y[ring + 1] * mesoElevation;
                    float a0 = Mth.clamp(MESO_DOME_ALPHA[ring] * strength * smoothstep(0.22F, 0.65F, unit.mesoStrength), 0.0F, 0.96F);
                    float a1 = Mth.clamp(MESO_DOME_ALPHA[ring + 1] * strength * smoothstep(0.22F, 0.65F, unit.mesoStrength), 0.0F, 0.96F);
                    if (a0 <= 0.005F && a1 <= 0.005F) continue;

                    float v0 = ring / (float) (MESO_DOME_R.length - 1);
                    float v1 = (ring + 1) / (float) (MESO_DOME_R.length - 1);

                    for (int seg = 0; seg < domeSegs; seg++) {
                        float u0 = (float) seg / (float) domeSegs;
                        float u1 = (float) (seg + 1) / (float) domeSegs;
                        float ang0 = u0 * Mth.TWO_PI + mesoSpin;
                        float ang1 = u1 * Mth.TWO_PI + mesoSpin;
                        float c0 = Mth.cos(ang0), s0 = Mth.sin(ang0);
                        float c1 = Mth.cos(ang1), s1 = Mth.sin(ang1);

                        float lump0 = 1.0F + 0.08F * Mth.sin(ang0 * 3.0F + 1.2F);
                        float lump1 = 1.0F + 0.08F * Mth.sin(ang1 * 3.0F + 1.2F);

                        float side0 = 0.88F + 0.24F * (c0 * 0.68F + s0 * 0.73F);
                        float side1 = 0.88F + 0.24F * (c1 * 0.68F + s1 * 0.73F);

                        float domeR = Mth.lerp(0.42F, baseR, dayBrightness * 0.96F);
                        float domeG = Mth.lerp(0.42F, baseG, dayBrightness * 0.98F);
                        float domeB = Mth.lerp(0.42F, baseB, dayBrightness * 1.02F);

                        emitProjectedCanopyVertex(consumer, mat, normalMat,
                                centerX + offX * 0.4F + c0 * rF0 * maxRadius * lump0, centerY + y0, centerZ + offZ * 0.4F + s0 * rF0 * maxRadius * lump0,
                                maxSafeDist, domeR * MESO_DOME_SHADE[ring] * side0, domeG * MESO_DOME_SHADE[ring] * side0, domeB * MESO_DOME_SHADE[ring] * side0,
                                a0, fogR, fogG, fogB, domeHaze, u0 * 2.0F, v0 * 0.65F);
                        emitProjectedCanopyVertex(consumer, mat, normalMat,
                                centerX + offX * 0.4F + c1 * rF0 * maxRadius * lump1, centerY + y0, centerZ + offZ * 0.4F + s1 * rF0 * maxRadius * lump1,
                                maxSafeDist, domeR * MESO_DOME_SHADE[ring] * side1, domeG * MESO_DOME_SHADE[ring] * side1, domeB * MESO_DOME_SHADE[ring] * side1,
                                a0, fogR, fogG, fogB, domeHaze, u1 * 2.0F, v0 * 0.65F);
                        emitProjectedCanopyVertex(consumer, mat, normalMat,
                                centerX + offX * 0.4F + c1 * rF1 * maxRadius * lump1, centerY + y1, centerZ + offZ * 0.4F + s1 * rF1 * maxRadius * lump1,
                                maxSafeDist, domeR * MESO_DOME_SHADE[ring + 1] * side1, domeG * MESO_DOME_SHADE[ring + 1] * side1, domeB * MESO_DOME_SHADE[ring + 1] * side1,
                                a1, fogR, fogG, fogB, domeHaze, u1 * 2.0F, v1 * 0.65F);
                        emitProjectedCanopyVertex(consumer, mat, normalMat,
                                centerX + offX * 0.4F + c0 * rF1 * maxRadius * lump0, centerY + y1, centerZ + offZ * 0.4F + s0 * rF1 * maxRadius * lump0,
                                maxSafeDist, domeR * MESO_DOME_SHADE[ring + 1] * side0, domeG * MESO_DOME_SHADE[ring + 1] * side0, domeB * MESO_DOME_SHADE[ring + 1] * side0,
                                a1, fogR, fogG, fogB, domeHaze, u0 * 2.0F, v1 * 0.65F);
                    }
                }
                continue;
            }

            boolean isCrown = (layer == 0);
            float[] yArr = isCrown ? CANOPY_Y_CROWN : CANOPY_Y_BASE;
            float[] aArr = isCrown ? CANOPY_ALPHA_CROWN : CANOPY_ALPHA_BASE;
            float[] shArr = isCrown ? CANOPY_SHADE_CROWN : CANOPY_SHADE_BASE;
            float layerSpin = isCrown ? spin * 0.55F : spin;

            for (int ring = 0; ring < CANOPY_R.length - 1; ring++) {
                float rF0 = CANOPY_R[ring];
                float rF1 = CANOPY_R[ring + 1];

                float y0 = yArr[ring] * yScale;
                float y1 = yArr[ring + 1] * yScale;

                float a0 = Mth.clamp(aArr[ring] * strength, 0.0F, 0.99F);
                float a1 = Mth.clamp(aArr[ring + 1] * strength, 0.0F, 0.99F);
                if (a0 <= 0.005F && a1 <= 0.005F) continue;

                float sway0 = Math.max(0.0F, 1.0F - rF0 * 2.5F);
                float sway1 = Math.max(0.0F, 1.0F - rF1 * 2.5F);

                float v0 = Mth.clamp(rF0 / 1.05F, 0.0F, 0.99F);
                float v1 = Mth.clamp(rF1 / 1.05F, 0.0F, 0.99F);

                float haze0 = Mth.clamp(aerialHaze * (isCrown ? 0.76F : 0.90F), 0.0F, 0.76F);
                float haze1 = Mth.clamp(aerialHaze * (isCrown ? 0.76F : 0.90F), 0.0F, 0.76F);

                for (int seg = 0; seg < segs; seg++) {
                    float u0 = (float) seg / (float) segs;
                    float u1 = (float) (seg + 1) / (float) segs;

                    float ang0 = u0 * Mth.TWO_PI + layerSpin;
                    float ang1 = u1 * Mth.TWO_PI + layerSpin;
                    float c0 = Mth.cos(ang0), s0 = Mth.sin(ang0);
                    float c1 = Mth.cos(ang1), s1 = Mth.sin(ang1);

                    float cont0 = 1.0F
                            + 0.09F * Mth.sin(ang0 * 2.0F + 0.7F)
                            + 0.065F * Mth.cos(ang0 * 3.0F - 1.1F)
                            + 0.035F * Mth.sin(ang0 * 5.0F + 2.3F);
                    float cont1 = 1.0F
                            + 0.09F * Mth.sin(ang1 * 2.0F + 0.7F)
                            + 0.065F * Mth.cos(ang1 * 3.0F - 1.1F)
                            + 0.035F * Mth.sin(ang1 * 5.0F + 2.3F);

                    float rad00 = rF0 * maxRadius * cont0;
                    float rad01 = rF0 * maxRadius * cont1;
                    float rad10 = rF1 * maxRadius * cont0;
                    float rad11 = rF1 * maxRadius * cont1;

                    float wave0 = Mth.sin(ang0 * 3.0F + rF0 * 8.0F) * 2.4F * yScale * rF0;
                    float wave1 = Mth.sin(ang1 * 3.0F + rF0 * 8.0F) * 2.4F * yScale * rF0;
                    float wave2 = Mth.sin(ang1 * 3.0F + rF1 * 8.0F) * 2.4F * yScale * rF1;
                    float wave3 = Mth.sin(ang0 * 3.0F + rF1 * 8.0F) * 2.4F * yScale * rF1;

                    float x00 = centerX + offX * sway0 + c0 * rad00;
                    float y00 = centerY + y0 + wave0;
                    float z00 = centerZ + offZ * sway0 + s0 * rad00;

                    float x01 = centerX + offX * sway0 + c1 * rad01;
                    float y01 = centerY + y0 + wave1;
                    float z01 = centerZ + offZ * sway0 + s1 * rad01;

                    float x11 = centerX + offX * sway1 + c1 * rad11;
                    float y11 = centerY + y1 + wave2;
                    float z11 = centerZ + offZ * sway1 + s1 * rad11;

                    float x10 = centerX + offX * sway1 + c0 * rad10;
                    float y10 = centerY + y1 + wave3;
                    float z10 = centerZ + offZ * sway1 + s0 * rad10;

                    float side0 = 0.86F + 0.22F * (c0 * 0.68F + s0 * 0.73F);
                    float side1 = 0.86F + 0.22F * (c1 * 0.68F + s1 * 0.73F);

                    float glow00 = computeBoltGlow(x00, y00, z00, activeBoltCount, glowRadSq);
                    float glow01 = computeBoltGlow(x01, y01, z01, activeBoltCount, glowRadSq);
                    float glow11 = computeBoltGlow(x11, y11, z11, activeBoltCount, glowRadSq);
                    float glow10 = computeBoltGlow(x10, y10, z10, activeBoltCount, glowRadSq);

                    // 4x circumferential UV tiling keeps outer mothership striations crisp (zero radial stretch!)
                    emitProjectedCanopyVertex(consumer, mat, normalMat, x00, y00, z00, maxSafeDist,
                            baseR * shArr[ring] * side0 + glow00 * 0.62F,
                            baseG * shArr[ring] * side0 + glow00 * 0.74F,
                            baseB * shArr[ring] * side0 + glow00 * 0.96F,
                            a0, fogR, fogG, fogB, haze0, u0 * 4.0F, v0);
                    emitProjectedCanopyVertex(consumer, mat, normalMat, x01, y01, z01, maxSafeDist,
                            baseR * shArr[ring] * side1 + glow01 * 0.62F,
                            baseG * shArr[ring] * side1 + glow01 * 0.74F,
                            baseB * shArr[ring] * side1 + glow01 * 0.96F,
                            a0, fogR, fogG, fogB, haze0, u1 * 4.0F, v0);
                    emitProjectedCanopyVertex(consumer, mat, normalMat, x11, y11, z11, maxSafeDist,
                            baseR * shArr[ring + 1] * side1 + glow11 * 0.62F,
                            baseG * shArr[ring + 1] * side1 + glow11 * 0.74F,
                            baseB * shArr[ring + 1] * side1 + glow11 * 0.96F,
                            a1, fogR, fogG, fogB, haze1, u1 * 4.0F, v1);
                    emitProjectedCanopyVertex(consumer, mat, normalMat, x10, y10, z10, maxSafeDist,
                            baseR * shArr[ring + 1] * side0 + glow10 * 0.62F,
                            baseG * shArr[ring + 1] * side0 + glow10 * 0.74F,
                            baseB * shArr[ring + 1] * side0 + glow10 * 0.96F,
                            a1, fogR, fogG, fogB, haze1, u0 * 4.0F, v1);
                }
            }
        }

        poseStack.popPose();
    }

    private static void collectSupercellPuffs(RenderUnit unit, int effLevel,
                                              float centerX, float centerY, float centerZ,
                                              float projScale, float farClip,
                                              float axDirX, float axDirZ, float animTime, float strength,
                                              float dayBrightness, int activeBoltCount,
                                              float fogR, float fogG, float fogB, float aerialHaze,
                                              boolean distantLod) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        float qualityMult = switch (quality) {
            case LOW -> 0.55F;
            case MEDIUM -> 0.84F;
            case HIGH -> 1.10F;
        };
        if (distantLod) {
            qualityMult *= 0.56F;
        }

        float maxRadius = unit.radius * projScale;
        float baseOmega = 0.0018F + effLevel * 0.0007F;
        float maxSafeDist = farClip * 0.85F;
        float yScale = (0.82F + effLevel * 0.14F) * projScale;

        float darkCore = switch (effLevel) {
            case 0 -> 0.84F;
            case 1 -> 0.74F;
            case 2 -> 0.64F;
            case 3 -> 0.56F;
            case 4 -> 0.49F;
            default -> 0.44F;
        };
        float litScale = darkCore * (0.48F + 0.52F * dayBrightness);
        float baseR = Mth.clamp(litScale * 0.93F, 0.20F, 0.96F);
        float baseG = Mth.clamp(litScale * 0.97F, 0.22F, 0.98F);
        float baseB = Mth.clamp(litScale * 1.05F, 0.26F, 1.00F);

        int tiers = effLevel >= 2 ? 5 : (effLevel == 1 ? 4 : 3);
        float glowRadSq = (72.0F + effLevel * 18.0F) * projScale;
        glowRadSq *= glowRadSq;

        float mesoDomeLift = unit.mesoStrength * 36.0F * projScale;
        boolean cameraBelow = centerY > -15.0F * projScale;

        for (int tier = 0; tier < tiers; tier++) {
            // When directly underneath the supercell, skip bright top-crown tier 4 so it never bleeds over the dark underside!
            if (tier == 4 && cameraBelow && unit.dist3D < unit.radius * 1.15F) {
                continue;
            }
            int count = Math.max(6, Math.round(TIER_COUNTS[tier] * (0.64F + effLevel * 0.10F) * qualityMult));
            float tierSpin = unit.rotationAngle * (tier == 0 ? 0.95F : (tier == 4 ? 0.65F : 0.45F))
                    + animTime * baseOmega * TIER_SPIN[tier];

            for (int i = 0; i < count; i++) {
                int sIdx = (tier * 173 + i * 7 + 19) & 1023;
                float sA = SEED_A[sIdx];
                float sB = SEED_B[sIdx];
                float sC = SEED_C[sIdx];
                float sD = SEED_D[sIdx];

                float u = (float) i / (float) count;
                float rFrac = Mth.lerp(sB, TIER_R_MIN[tier], TIER_R_MAX[tier]);

                float spiralTwist = (tier == 1 || tier == 2) ? (rFrac * 2.0F) : (tier * 0.55F);
                float jitterAng = (sA - 0.5F) * (Mth.TWO_PI / count) * 1.05F;
                float angle = u * Mth.TWO_PI + tierSpin + spiralTwist + jitterAng;

                float contour = 1.0F
                        + 0.09F * Mth.sin(angle * 2.0F + 0.7F)
                        + 0.065F * Mth.cos(angle * 3.0F - 1.1F)
                        + 0.035F * Mth.sin(angle * 5.0F + 2.3F);
                float dist = rFrac * maxRadius * contour;

                float billowY = Mth.sin(animTime * 0.020F + sC * Mth.TWO_PI) * 2.0F * projScale;
                float mesoExtraY = (tier == 4 && rFrac < 0.34F)
                        ? mesoDomeLift * (1.0F - rFrac / 0.34F)
                        : (tier == 0 ? -unit.mesoStrength * 4.5F * projScale : 0.0F);
                float localY = Mth.lerp(sC, TIER_Y_LOW[tier], TIER_Y_HIGH[tier]) * yScale + billowY + mesoExtraY;

                float offX = (tier == 0 && unit.tornado != null)
                        ? TornadoRenderer.getFunnelOffsetX(unit.tornado.scale, unit.tornado.type, 0.88F, animTime) * projScale
                        : 0.0F;
                float offZ = (tier == 0 && unit.tornado != null)
                        ? TornadoRenderer.getFunnelOffsetZ(unit.tornado.scale, unit.tornado.type, 0.88F, animTime) * projScale
                        : 0.0F;

                float px = centerX + offX + Mth.cos(angle) * dist;
                float py = centerY + localY;
                float pz = centerZ + offZ + Mth.sin(angle) * dist;

                float puffW = (17.0F + effLevel * 8.0F) * TIER_SIZE[tier] * (0.80F + sA * 0.42F) * (0.55F + 0.45F * strength) * projScale;
                float aspect = switch (tier) {
                    case 0 -> 0.56F + sD * 0.16F;
                    case 4 -> 0.68F + sD * 0.18F;
                    default -> 0.46F + sD * 0.16F;
                };
                float puffH = puffW * aspect;

                float pDistSq = px * px + py * py + pz * pz;
                if (pDistSq > maxSafeDist * maxSafeDist) {
                    float s = maxSafeDist / Mth.sqrt(pDistSq);
                    px *= s;
                    py *= s;
                    pz *= s;
                    puffW *= s;
                    puffH *= s;
                }

                float rollAngle = (sD - 0.5F) * (tier == 0 ? 0.90F : 0.36F) + Mth.sin(animTime * 0.01F + sA * 6.28F) * 0.05F;
                float sideLight = 0.86F + 0.22F * (Mth.cos(angle) * 0.68F + Mth.sin(angle) * 0.73F);
                float shade = TIER_SHADE[tier] * sideLight * (0.90F + sB * 0.18F);

                float localGlow = computeBoltGlow(px, py, pz, activeBoltCount, glowRadSq);

                float cr = Mth.clamp(baseR * shade + localGlow * 0.64F, 0.14F, 1.0F);
                float cg = Mth.clamp(baseG * shade + localGlow * 0.76F, 0.16F, 1.0F);
                float cb = Mth.clamp(baseB * shade + localGlow * 0.96F, 0.20F, 1.0F);

                float cloudHaze = Mth.clamp(aerialHaze * (0.90F - tier * 0.04F), 0.0F, 0.76F);
                cr = Mth.lerp(cloudHaze, cr, fogR);
                cg = Mth.lerp(cloudHaze, cg, fogG);
                cb = Mth.lerp(cloudHaze, cb, fogB);

                float alphaBase = (tier == 0 ? 0.84F : (tier == 3 ? 0.66F : 0.76F));
                float alpha = Mth.clamp(alphaBase * strength * (0.86F + sC * 0.14F), 0.08F, 0.88F);

                int quadIdx = (tier == 4) ? QUAD_TURRET : ((tier == 1 || tier == 2) ? QUAD_SHELF : ((tier + i) % 3));
                boolean flipU = (sIdx & 1) == 0;

                addStormPuffSplit(
                        px, py, pz, centerX, centerZ, axDirX, axDirZ,
                        puffW, puffH, rollAngle, cr, cg, cb, alpha, quadIdx, flipU
                );
            }
        }
    }

    /**
     * Spiral condensation collar & subtle veil hugging the funnel (strictly size-capped so no giant
     * gray puffs ever pop in front of distant wedges!).
     */
    private static void collectFunnelCondensationPuffs(TornadoScale scale, TornadoType type,
                                                       float centerX, float centerY, float centerZ, float projScale,
                                                       float axDirX, float axDirZ,
                                                       float descentProgress, float animTime, float strength,
                                                       float flashBoost,
                                                       float fogR, float fogG, float fogB,
                                                       float aerialHaze, float baseHorizonFade) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int count = switch (quality) {
            case LOW -> 10;
            case MEDIUM -> 16;
            case HIGH -> 22;
        };

        float touchdown = TornadoRenderer.computeTouchdown(descentProgress);
        float minT = 1.0F - touchdown;
        float totalH = scale.height * projScale;
        float spinMult = 0.72F + scale.level * 0.34F;

        float toneBoost = type == TornadoType.ROPE ? 1.22F : (type == TornadoType.WEDGE ? 0.84F : 1.08F);
        float baseR = Mth.clamp(scale.red * toneBoost + flashBoost * 0.22F, 0.18F, 0.96F);
        float baseG = Mth.clamp(scale.green * toneBoost + flashBoost * 0.26F, 0.20F, 0.98F);
        float baseB = Mth.clamp(scale.blue * toneBoost + flashBoost * 0.34F, 0.24F, 1.00F);

        for (int i = 0; i < count; i++) {
            int sIdx = (601 + i * 11) & 1023;
            float sA = SEED_A[sIdx];
            float sB = SEED_B[sIdx];
            float sC = SEED_C[sIdx];

            float rawCycle = (sA + animTime * 0.0040F * spinMult) % 1.0F;
            float hFrac = (i % 2 == 0)
                    ? Mth.lerp(rawCycle, 0.68F, 0.96F)
                    : Mth.lerp(rawCycle, Math.max(0.18F, minT + 0.10F), 0.92F);

            if (hFrac < minT + 0.05F) continue;

            float fRad = scale.getFunnelRadiusAt(hFrac, type) * (0.55F + 0.45F * strength) * projScale;
            float offX = TornadoRenderer.getFunnelOffsetX(scale, type, hFrac, animTime) * projScale;
            float offZ = TornadoRenderer.getFunnelOffsetZ(scale, type, hFrac, animTime) * projScale;

            float ang = sB * Mth.TWO_PI + animTime * (0.042F * spinMult) + hFrac * 4.2F;
            float orbitR = fRad * (0.82F + sC * 0.30F);

            float px = centerX + offX + Mth.cos(ang) * orbitR;
            float py = centerY + hFrac * totalH;
            float pz = centerZ + offZ + Mth.sin(ang) * orbitR;

            // Cap puff size cleanly so wide Wedges never emit giant popping foreground clouds!
            float maxCap = (hFrac > 0.68F ? 16.0F : 10.5F) * projScale;
            float puffW = Math.min(maxCap, fRad * (0.54F + sC * 0.34F) + (1.8F + scale.level * 0.8F) * projScale);
            float puffH = puffW * (0.58F + sB * 0.20F);
            float rollAngle = animTime * 0.018F * ((i % 2 == 0) ? 1.0F : -1.0F) + sA * Mth.TWO_PI;

            float env = smoothstep(0.0F, 0.24F, rawCycle) * (1.0F - smoothstep(0.76F, 1.0F, rawCycle));
            float collarBoost = hFrac > 0.68F ? 1.25F : 0.72F;
            float bFade = Mth.lerp(baseHorizonFade, 1.0F, smoothstep(0.0F, 0.26F, hFrac));
            float alpha = Mth.clamp(0.34F * env * collarBoost * strength * bFade, 0.02F, 0.50F);

            float shade = (0.78F + 0.22F * Mth.cos(ang - 0.7F)) * (hFrac > 0.72F ? 0.86F : 1.02F);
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
     * Swirling volumetric low-altitude ground dust & debris cloud (Photo 4!).
     * Lifts smoothly as funnel approaches touchdown (descentProgress >= 0.72) with zero distant sphere popping!
     */
    private static void collectGroundDustCloudPuffs(TornadoScale scale, TornadoType type,
                                                    float centerX, float centerY, float centerZ, float projScale,
                                                    float axDirX, float axDirZ,
                                                    float descentProgress, float animTime, float strength,
                                                    float flashBoost,
                                                    float fogR, float fogG, float fogB,
                                                    float aerialHaze, float baseHorizonFade) {
        if (descentProgress <= 0.72F) {
            return;
        }
        float tNorm = smoothstep(0.72F, 1.0F, descentProgress);
        float debrisStrength = tNorm * tNorm * strength;
        if (debrisStrength <= 0.02F) {
            return;
        }

        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        int dustCount = switch (quality) {
            case LOW -> 16;
            case MEDIUM -> 24;
            case HIGH -> 34;
        };

        float baseR = scale.baseRadius * type.baseRadiusMult * (0.58F + 0.42F * strength) * projScale;
        float maxCloudH = (4.4F + scale.level * 2.0F) * (type == TornadoType.WEDGE ? 1.25F : 1.0F) * projScale;
        float spinMult = 0.85F + scale.level * 0.35F;

        float dr = Mth.clamp(scale.debrisRed + flashBoost * 0.16F, 0.18F, 0.88F);
        float dg = Mth.clamp(scale.debrisGreen + flashBoost * 0.16F, 0.16F, 0.85F);
        float db = Mth.clamp(scale.debrisBlue + flashBoost * 0.20F, 0.15F, 0.82F);

        for (int i = 0; i < dustCount; i++) {
            int sIdx = (811 + i * 17) & 1023;
            float sA = SEED_A[sIdx];
            float sB = SEED_B[sIdx];
            float sC = SEED_C[sIdx];
            float sD = SEED_D[sIdx];

            boolean outer = (i % 3 == 0);
            float ang = (i / (float) dustCount) * Mth.TWO_PI
                    + animTime * (outer ? 0.048F : 0.082F) * spinMult
                    + sA * 1.2F;

            float radMult = outer ? (1.40F + sB * 1.10F) : (0.60F + sB * 0.88F);
            float dist = baseR * radMult;

            float liftPhase = (sC + animTime * 0.012F * spinMult) % 1.0F;
            float py = centerY + (0.5F + liftPhase * maxCloudH * (outer ? 0.74F : 0.98F));
            float px = centerX + Mth.cos(ang) * dist;
            float pz = centerZ + Mth.sin(ang) * dist;

            float puffW = Math.min(18.0F * projScale,
                    baseR * (outer ? (0.85F + sD * 0.50F) : (0.66F + sD * 0.42F)) + (1.5F + scale.level * 0.5F) * projScale);
            float puffH = puffW * (0.52F + sB * 0.18F);
            float rollAngle = animTime * (outer ? -0.035F : 0.055F) * ((i & 1) == 0 ? 1.0F : -1.0F) + sD * Mth.TWO_PI;

            float lifeEnv = smoothstep(0.0F, 0.20F, liftPhase) * (1.0F - smoothstep(0.68F, 1.0F, liftPhase));
            float baseA = (outer ? 0.40F : 0.64F) * scale.debrisAlpha * debrisStrength * (0.35F + 0.65F * lifeEnv);
            baseA *= Mth.lerp(baseHorizonFade, 1.0F, 0.65F);

            float shade = 0.80F + 0.24F * (Mth.cos(ang) * 0.65F + Mth.sin(ang) * 0.75F);
            float haze = Mth.clamp(aerialHaze * 1.16F + baseHorizonFade * 0.22F, 0.0F, 0.88F);

            float cr = Mth.lerp(haze, dr * shade, fogR);
            float cg = Mth.lerp(haze, dg * shade, fogG);
            float cb = Mth.lerp(haze, db * shade, fogB);

            addStormPuffSplit(
                    px, py, pz, centerX, centerZ, axDirX, axDirZ,
                    puffW, puffH, rollAngle, cr, cg, cb, Mth.clamp(baseA, 0.02F, 0.74F),
                    QUAD_DUST, (i & 1) == 0
            );
        }

        // Low, wide, ultra-soft horizon mist cushion (NEVER tall gray spheres in front of the funnel!)
        if (baseHorizonFade > 0.10F) {
            for (int i = 0; i < 6; i++) {
                float ang = (i / 6.0F) * Mth.TWO_PI + animTime * 0.012F;
                float dist = baseR * (1.0F + (i % 2) * 0.85F);
                float px = centerX + Mth.cos(ang) * dist;
                float py = centerY + (0.8F + (i % 2) * 1.2F) * projScale;
                float pz = centerZ + Mth.sin(ang) * dist;

                float puffW = Math.min(24.0F * projScale, baseR * 1.35F + 8.0F * projScale);
                float puffH = puffW * 0.26F;
                float alpha = 0.22F * baseHorizonFade * debrisStrength;

                float cr = Mth.lerp(0.88F, dr, fogR);
                float cg = Mth.lerp(0.88F, dg, fogG);
                float cb = Mth.lerp(0.88F, db, fogB);

                addStormPuffSplit(
                        px, py, pz, centerX, centerZ, axDirX, axDirZ,
                        puffW, puffH, 0.0F, cr, cg, cb, alpha,
                        QUAD_DUST, (i & 1) == 0
                );
            }
        }
    }

    private static float computeIntraCloudPulse(int effLevel, float mesoStrength, float animTime, int seed) {
        if (effLevel < 3 && mesoStrength < 0.62F) return 0.0F;
        float period = effLevel >= 5 ? 64.0F : (effLevel >= 4 ? 95.0F : 138.0F);
        float phase = ((animTime + (seed & 31) * 17.3F) % period) / period;
        if (phase < 0.042F) {
            return Mth.sin((phase / 0.042F) * Mth.PI) * 0.90F;
        }
        if (phase > 0.062F && phase < 0.098F) {
            return Mth.sin(((phase - 0.062F) / 0.036F) * Mth.PI) * 0.62F;
        }
        return 0.0F;
    }

    private static int buildIntraCloudBolts(int effLevel,
                                            float cloudCenterX, float cloudCenterY, float cloudCenterZ, float projScale,
                                            float animTime, float flashBoost, int entitySeed) {
        int boltCount = effLevel >= 5 ? 2 : 1;
        int boltTick = (int) (animTime / 5.0F);
        float boltSpan = (40.0F + effLevel * 15.0F) * projScale;

        for (int b = 0; b < boltCount; b++) {
            BoltPolyline bolt = ACTIVE_BOLTS[b];
            int sBase = Math.abs(boltTick * 37 + b * 97 + entitySeed * 19) & 1023;

            float startAng = SEED_A[sBase] * Mth.TWO_PI;
            float startR = (8.0F + SEED_B[sBase] * 18.0F) * projScale;

            float x = cloudCenterX + Mth.cos(startAng) * startR;
            float y = cloudCenterY - 2.0F * projScale + (SEED_C[sBase] - 0.35F) * 8.0F * projScale;
            float z = cloudCenterZ + Mth.sin(startAng) * startR;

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
                float jitterMag = (3.5F + effLevel * 0.7F) * projScale;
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
     * 3-layer radiant electric-glow intra-cloud lightning (wide atmospheric bloom + plasma halo + pure white core)
     * with distance-adaptive width so bolts glow dramatically instead of collapsing into thin 1px wireframes!
     */
    private static void renderActiveBolts(PoseStack poseStack, MultiBufferSource bufferSource,
                                          RenderType lightningType, int boltCount, float projScale,
                                          float dist3D, float camRx, float camRy, float camRz, float aerialHaze) {
        VertexConsumer consumer = bufferSource.getBuffer(lightningType);
        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();

        float hazeFade = 1.0F - aerialHaze * 0.48F;
        // Gently widen glow with distance so distant bolts keep visible luminous bloom
        float distMult = Mth.clamp(1.0F + (dist3D - 80.0F) * 0.004F, 1.0F, 1.9F);
        float wScale = projScale * distMult;

        for (int b = 0; b < boltCount; b++) {
            BoltPolyline bolt = ACTIVE_BOLTS[b];
            float alpha = Mth.clamp(bolt.intensity * hazeFade, 0.14F, 0.98F);

            // Layer 1: Wide soft electric-blue atmospheric bloom
            drawContinuousPolyline(
                    consumer, mat, bolt.mx, bolt.my, bolt.mz, bolt.mainCount,
                    3.20F * wScale, 0.90F * wScale,
                    0.42F, 0.68F, 1.00F, alpha * 0.18F,
                    camRx, camRy, camRz
            );
            // Layer 2: Vivid cyan-white plasma halo
            drawContinuousPolyline(
                    consumer, mat, bolt.mx, bolt.my, bolt.mz, bolt.mainCount,
                    1.25F * wScale, 0.34F * wScale,
                    0.70F, 0.88F, 1.00F, alpha * 0.44F,
                    camRx, camRy, camRz
            );
            // Layer 3: Razor-hot pure-white core
            drawContinuousPolyline(
                    consumer, mat, bolt.mx, bolt.my, bolt.mz, bolt.mainCount,
                    0.34F * wScale, 0.10F * wScale,
                    0.98F, 0.99F, 1.00F, alpha * 0.98F,
                    camRx, camRy, camRz
            );

            for (int br = 0; br < bolt.branchCount; br++) {
                int len = bolt.branchLen[br];
                drawContinuousPolyline(
                        consumer, mat, bolt.bx[br], bolt.by[br], bolt.bz[br], len,
                        1.65F * wScale, 0.42F * wScale,
                        0.44F, 0.72F, 1.00F, alpha * 0.14F,
                        camRx, camRy, camRz
                );
                drawContinuousPolyline(
                        consumer, mat, bolt.bx[br], bolt.by[br], bolt.bz[br], len,
                        0.68F * wScale, 0.18F * wScale,
                        0.72F, 0.88F, 1.00F, alpha * 0.34F,
                        camRx, camRy, camRz
                );
                drawContinuousPolyline(
                        consumer, mat, bolt.bx[br], bolt.by[br], bolt.bz[br], len,
                        0.20F * wScale, 0.055F * wScale,
                        0.96F, 0.98F, 1.00F, alpha * 0.88F,
                        camRx, camRy, camRz
                );
            }
        }

        poseStack.popPose();
    }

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
            float a = baseAlpha * (1.0F - frac * 0.50F);

            int iPrev = Math.max(0, i - 1);
            int iNext = Math.min(count - 1, i + 1);
            float tx = px[iNext] - px[iPrev];
            float ty = py[iNext] - py[iPrev];
            float tz = pz[iNext] - pz[iPrev];

            float vx = px[i], vy = py[i], vz = pz[i];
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

    private static float computeBoltGlow(float px, float py, float pz, int activeBoltCount, float glowRadSq) {
        if (activeBoltCount <= 0) return 0.0F;
        float glow = 0.0F;
        for (int b = 0; b < activeBoltCount; b++) {
            BoltPolyline bolt = ACTIVE_BOLTS[b];
            float ddx = px - bolt.glowCenterX;
            float ddy = py - bolt.glowCenterY;
            float ddz = pz - bolt.glowCenterZ;
            float dSq = ddx * ddx + ddy * ddy + ddz * ddz;
            float falloff = 1.0F / (1.0F + dSq / glowRadSq);
            glow += bolt.intensity * falloff * falloff * 0.90F;
        }
        return Mth.clamp(glow, 0.0F, 0.95F);
    }

    private static void emitProjectedCanopyVertex(VertexConsumer consumer, Matrix4f mat, Matrix3f normalMat,
                                                  float x, float y, float z, float maxSafeDist,
                                                  float r, float g, float b, float a,
                                                  float fogR, float fogG, float fogB, float haze,
                                                  float u, float v) {
        float distSq = x * x + y * y + z * z;
        if (distSq > maxSafeDist * maxSafeDist) {
            float s = maxSafeDist / Mth.sqrt(distSq);
            x *= s;
            y *= s;
            z *= s;
        }
        float cr = Mth.clamp(Mth.lerp(haze, Mth.clamp(r, 0.08F, 1.0F), fogR), 0.0F, 1.0F);
        float cg = Mth.clamp(Mth.lerp(haze, Mth.clamp(g, 0.10F, 1.0F), fogG), 0.0F, 1.0F);
        float cb = Mth.clamp(Mth.lerp(haze, Mth.clamp(b, 0.13F, 1.0F), fogB), 0.0F, 1.0F);
        addBlockVertex(consumer, mat, normalMat, x, y, z, cr, cg, cb, Mth.clamp(a, 0.0F, 1.0F), u, v);
    }

    private static void addSafeSingleListPuff(List<CloudPuff> target,
                                              float px, float py, float pz,
                                              float puffW, float puffH, float maxSafeDist,
                                              float rollAngle, float r, float g, float b, float a,
                                              int quadIdx, boolean flipU) {
        float distSq = px * px + py * py + pz * pz;
        if (distSq > maxSafeDist * maxSafeDist) {
            float s = maxSafeDist / Mth.sqrt(distSq);
            px *= s;
            py *= s;
            pz *= s;
            puffW *= s;
            puffH *= s;
            distSq = maxSafeDist * maxSafeDist;
        }
        if (distSq < 12.0F) {
            float nearFade = Mth.clamp((Mth.sqrt(distSq) - 1.5F) / 2.0F, 0.0F, 1.0F);
            a *= nearFade;
            if (a <= 0.01F) return;
        }
        CloudPuff puff = STORM_POOL.obtain();
        puff.set(px, py, pz, puffW, puffH, rollAngle, r, g, b, a, distSq, quadIdx, flipU);
        target.add(puff);
    }

    private static void addStormPuffSplit(float px, float py, float pz,
                                          float centerX, float centerZ,
                                          float axDirX, float axDirZ,
                                          float puffW, float puffH, float rollAngle,
                                          float r, float g, float b, float a,
                                          int quadIdx, boolean flipU) {
        double distSq = (double) px * px + (double) py * py + (double) pz * pz;
        if (distSq < 12.0) {
            float nearFade = Mth.clamp((float) ((Math.sqrt(distSq) - 1.5) / 2.0), 0.0F, 1.0F);
            a *= nearFade;
            if (a <= 0.01F) return;
        }

        CloudPuff puff = STORM_POOL.obtain();
        puff.set(px, py, pz, puffW, puffH, rollAngle, r, g, b, a, distSq, quadIdx, flipU);

        float relDepth = (px - centerX) * axDirX + (pz - centerZ) * axDirZ;
        if (relDepth > 0.0F) {
            BACK_PUFFS.add(puff);
        } else {
            FRONT_PUFFS.add(puff);
        }
    }

    private static void renderStormSkyOvercast(PoseStack poseStack, MultiBufferSource bufferSource,
                                               float stormIntensity, float flashIntensity, int dominantScale,
                                               float fogR, float fogG, float fogB) {
        VertexConsumer consumer = bufferSource.getBuffer(ModRenderTypes.skyDome());
        poseStack.pushPose();
        Matrix4f mat = poseStack.last().pose();

        float darkScale = 0.34F + dominantScale * 0.10F;
        float maxAlpha = Mth.clamp(stormIntensity * darkScale * 0.84F, 0.0F, 0.82F);

        float topR = dominantScale >= 4 ? 0.13F : (dominantScale >= 2 ? 0.19F : 0.34F);
        float topG = dominantScale >= 4 ? 0.16F : (dominantScale >= 2 ? 0.23F : 0.38F);
        float topB = dominantScale >= 4 ? 0.21F : (dominantScale >= 2 ? 0.29F : 0.46F);

        if (flashIntensity > 0.01F) {
            float fl = Mth.clamp(flashIntensity * 0.45F, 0.0F, 0.55F);
            topR = Mth.lerp(fl, topR, 0.72F);
            topG = Mth.lerp(fl, topG, 0.82F);
            topB = Mth.lerp(fl, topB, 0.98F);
        }

        float radius = 64.0F;
        int slices = 16;
        int stacks = 8;
        for (int st = 0; st < stacks; st++) {
            float t0 = st / (float) stacks;
            float t1 = (st + 1) / (float) stacks;
            float phi0 = 0.02F + t0 * (Mth.HALF_PI - 0.02F);
            float phi1 = 0.02F + t1 * (Mth.HALF_PI - 0.02F);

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
     * Complementary distant fair-weather snow-white cumulus banks aligned dynamically to StormCell LCL altitude!
     */
    private static void renderAmbientSkyClouds(PoseStack poseStack, MultiBufferSource bufferSource,
                                               Camera camera, Frustum frustum, float dayBrightness,
                                               float skyClock, float stormIntensity, float flashIntensity,
                                               int dominantScale, float fogR, float fogG, float fogB,
                                               float farClip, List<ClientStormTracker.TrackedStorm> activeStorms) {
        TornadoPerformance.Quality quality = TornadoPerformance.getQuality();
        boolean hasActiveStormCells = !activeStorms.isEmpty();
        int baseClusters = switch (quality) {
            case LOW -> 10;
            case MEDIUM -> 14;
            case HIGH -> 20;
        };
        int clusterCount = hasActiveStormCells ? Math.max(6, baseClusters / 2) : baseClusters;
        int puffsPerCluster = quality == TornadoPerformance.Quality.LOW ? 3 : 5;

        Vec3 camPos = camera.getPosition();
        Vector3f camLeft = camera.getLeftVector();
        Vector3f camUp = camera.getUpVector();
        float rx = -camLeft.x(), ry = -camLeft.y(), rz = -camLeft.z();
        float ux = camUp.x(), uy = camUp.y(), uz = camUp.z();

        float stormDark = 1.0F - stormIntensity * (0.34F + dominantScale * 0.06F);
        float baseR = Mth.clamp(dayBrightness * stormDark * 1.00F + flashIntensity * 0.34F, 0.20F, 1.0F);
        float baseG = Mth.clamp(dayBrightness * stormDark * 1.00F + flashIntensity * 0.38F, 0.22F, 1.0F);
        float baseB = Mth.clamp(dayBrightness * stormDark * 1.01F + flashIntensity * 0.48F, 0.26F, 1.0F);

        // Align LCL altitude dynamically with active StormCells (or ground+78 fallback on Superflat/mountains)
        float cloudAltitude = 148.0F;
        if (hasActiveStormCells) {
            double ySum = 0.0;
            int yCnt = 0;
            for (int i = 0; i < activeStorms.size(); i++) {
                ClientStormTracker.TrackedStorm s = activeStorms.get(i);
                if (!s.hasTornado()) {
                    ySum += s.y;
                    yCnt++;
                }
            }
            if (yCnt > 0) {
                cloudAltitude = (float) (ySum / yCnt);
            }
        }

        float cellSpan = Math.min(480.0F, farClip * 1.50F);
        float halfSpan = cellSpan * 0.5F;
        float driftSpeed = 0.055F + stormIntensity * (0.12F + dominantScale * 0.05F);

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

            float relY = (cloudAltitude + (sC - 0.5F) * 4.0F) - (float) camPos.y;
            float baseW = (24.0F + sC * 22.0F) * (1.0F + stormIntensity * 0.20F);

            double wx = camPos.x + relX;
            double wy = camPos.y + relY;
            double wz = camPos.z + relZ;
            double cRad = baseW * 1.8;
            if (!frustum.isVisible(new AABB(wx - cRad, wy - baseW, wz - cRad, wx + cRad, wy + baseW, wz + cRad))) {
                continue;
            }

            float clusterYaw = sD * Mth.TWO_PI;
            float cy = Mth.cos(clusterYaw);
            float sy = Mth.sin(clusterYaw);

            float skyFogBlend = smoothstep(halfSpan * 0.48F, halfSpan * 0.96F, horizDist) * 0.60F;
            float alpha = Mth.clamp((0.84F + stormIntensity * 0.08F) * edgeFade, 0.0F, 0.92F);

            for (int k = 0; k < puffsPerCluster; k++) {
                int pSeed = (sIdx + k * 31) & 1023;
                float lx = SKY_OX[k] * baseW * (0.85F + SEED_A[pSeed] * 0.30F);
                float lz = SKY_OZ[k] * baseW * (0.85F + SEED_B[pSeed] * 0.30F);

                float px = relX + (lx * cy - lz * sy);
                float py = relY + SKY_OY[k] * baseW * 0.55F + (SEED_C[pSeed] - 0.5F) * 1.0F;
                float pz = relZ + (lx * sy + lz * cy);

                float pw = baseW * SKY_OS[k] * (0.88F + SEED_D[pSeed] * 0.26F);
                // Plump rounded cumulus shapes (never thin flat grey pancakes!)
                float ph = pw * (0.64F + SEED_A[pSeed] * 0.14F);
                float roll = (SEED_B[pSeed] - 0.5F) * 0.12F;

                float sh = SKY_SH[k];
                float r = Mth.lerp(skyFogBlend, Mth.clamp(baseR * sh, 0.0F, 1.0F), fogR);
                float g = Mth.lerp(skyFogBlend, Mth.clamp(baseG * sh, 0.0F, 1.0F), fogG);
                float b = Mth.lerp(skyFogBlend, Mth.clamp(baseB * sh, 0.0F, 1.0F), fogB);

                double distSq = (double) px * px + (double) py * py + (double) pz * pz;
                CloudPuff puff = SKY_POOL.obtain();
                puff.set(px, py, pz, pw, ph, roll, r, g, b, alpha, distSq, (k >= 3) ? QUAD_CUMULUS : ((i + k) % 2), (pSeed & 1) == 0);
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
