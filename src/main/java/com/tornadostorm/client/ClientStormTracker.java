package com.tornadostorm.client;

import com.tornadostorm.network.StormSyncPacket;
import com.tornadostorm.storm.StormStage;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.util.Mth;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-common client-side tracker of all active storm cells in the current dimension
 * (NO net.minecraft.client.* imports so dedicated servers can safely load packet references).
 * Consumed by TornadoSkyRenderer, WeatherRadarRenderer, and DopplerRadarScreen.
 */
public final class ClientStormTracker {

    public static final class TrackedStorm {
        public final int id;

        public double prevX, prevY, prevZ;
        public double x, y, z;
        public double targetX, targetY, targetZ;

        public float prevRadius, radius, targetRadius;
        public float prevTopHeight, topHeight, targetTopHeight;

        public int stageId;
        public float prevStageProgress, stageProgress, targetStageProgress;
        public float prevLifecycleProgress, lifecycleProgress, targetLifecycleProgress;
        public float prevIntensity, intensity, targetIntensity;
        public float prevMesocycloneStrength, mesocycloneStrength, targetMesocycloneStrength;
        public float prevRainIntensity, rainIntensity, targetRainIntensity;

        public boolean hasTornado;
        public int tornadoScaleLevel;
        public float moveDirX;
        public float moveDirZ;

        public float prevRotationAngle, rotationAngle, targetRotationAngle;

        public TrackedStorm(StormSyncPacket.StormSummary s) {
            this.id = s.id();
            this.prevX = this.x = this.targetX = s.x();
            this.prevY = this.y = this.targetY = s.y();
            this.prevZ = this.z = this.targetZ = s.z();
            this.prevRadius = this.radius = this.targetRadius = s.radius();
            this.prevTopHeight = this.topHeight = this.targetTopHeight = s.topHeight();
            this.stageId = s.stageId();
            this.prevStageProgress = this.stageProgress = this.targetStageProgress = s.stageProgress();
            this.prevLifecycleProgress = this.lifecycleProgress = this.targetLifecycleProgress = s.lifecycleProgress();
            this.prevIntensity = this.intensity = this.targetIntensity = s.intensity();
            this.prevMesocycloneStrength = this.mesocycloneStrength = this.targetMesocycloneStrength = s.mesocycloneStrength();
            this.prevRainIntensity = this.rainIntensity = this.targetRainIntensity = s.rainIntensity();
            this.hasTornado = s.hasTornado();
            this.tornadoScaleLevel = s.tornadoScaleLevel();
            this.moveDirX = s.moveDirX();
            this.moveDirZ = s.moveDirZ();
            this.prevRotationAngle = this.rotationAngle = this.targetRotationAngle = s.rotationAngle();
        }

        public void update(StormSyncPacket.StormSummary s) {
            this.targetX = s.x();
            this.targetY = s.y();
            this.targetZ = s.z();
            this.targetRadius = s.radius();
            this.targetTopHeight = s.topHeight();
            if (this.stageId != s.stageId()) {
                this.stageId = s.stageId();
                this.prevStageProgress = this.stageProgress = s.stageProgress();
            }
            this.targetStageProgress = s.stageProgress();
            this.targetLifecycleProgress = s.lifecycleProgress();
            this.targetIntensity = s.intensity();
            this.targetMesocycloneStrength = s.mesocycloneStrength();
            this.targetRainIntensity = s.rainIntensity();
            this.hasTornado = s.hasTornado();
            this.tornadoScaleLevel = s.tornadoScaleLevel();
            this.moveDirX = s.moveDirX();
            this.moveDirZ = s.moveDirZ();
            this.targetRotationAngle = s.rotationAngle();
        }

        public void tickClient() {
            this.prevX = this.x;
            this.prevY = this.y;
            this.prevZ = this.z;
            this.x = Mth.lerp(0.24, this.x, this.targetX);
            this.y = Mth.lerp(0.24, this.y, this.targetY);
            this.z = Mth.lerp(0.24, this.z, this.targetZ);

            this.prevRadius = this.radius;
            this.radius = Mth.lerp(0.20F, this.radius, this.targetRadius);

            this.prevTopHeight = this.topHeight;
            this.topHeight = Mth.lerp(0.20F, this.topHeight, this.targetTopHeight);

            this.prevStageProgress = this.stageProgress;
            this.stageProgress = Mth.lerp(0.22F, this.stageProgress, this.targetStageProgress);

            this.prevLifecycleProgress = this.lifecycleProgress;
            this.lifecycleProgress = Mth.lerp(0.22F, this.lifecycleProgress, this.targetLifecycleProgress);

            this.prevIntensity = this.intensity;
            this.intensity = Mth.lerp(0.20F, this.intensity, this.targetIntensity);

            this.prevMesocycloneStrength = this.mesocycloneStrength;
            this.mesocycloneStrength = Mth.lerp(0.20F, this.mesocycloneStrength, this.targetMesocycloneStrength);

            this.prevRainIntensity = this.rainIntensity;
            this.rainIntensity = Mth.lerp(0.20F, this.rainIntensity, this.targetRainIntensity);

            this.prevRotationAngle = this.rotationAngle;
            float diff = this.targetRotationAngle - this.rotationAngle;
            if (Math.abs(diff) > 3.0F) {
                this.rotationAngle = this.targetRotationAngle;
                this.prevRotationAngle = this.rotationAngle;
            } else {
                this.rotationAngle = Mth.lerp(0.25F, this.rotationAngle, this.targetRotationAngle);
            }
        }

        public int getId() {
            return this.id;
        }

        public double getInterpX(float partialTick) {
            return Mth.lerp(partialTick, this.prevX, this.x);
        }

        public double getInterpY(float partialTick) {
            return Mth.lerp(partialTick, this.prevY, this.y);
        }

        public double getInterpZ(float partialTick) {
            return Mth.lerp(partialTick, this.prevZ, this.z);
        }

        public float getRadius() {
            return this.radius;
        }

        public float getInterpRadius(float partialTick) {
            return Mth.lerp(partialTick, this.prevRadius, this.radius);
        }

        public float getTopHeight() {
            return this.topHeight;
        }

        public float getInterpTopHeight(float partialTick) {
            return Mth.lerp(partialTick, this.prevTopHeight, this.topHeight);
        }

        public int getStageId() {
            return this.stageId;
        }

        public StormStage getStage() {
            return StormStage.byId(this.stageId);
        }

        public float getStageProgress() {
            return this.stageProgress;
        }

        public float getInterpStageProgress(float partialTick) {
            return Mth.lerp(partialTick, this.prevStageProgress, this.stageProgress);
        }

        public float getLifecycleProgress() {
            return this.lifecycleProgress;
        }

        public float getInterpLifecycleProgress(float partialTick) {
            return Mth.lerp(partialTick, this.prevLifecycleProgress, this.lifecycleProgress);
        }

        public float getIntensity() {
            return this.intensity;
        }

        public float getInterpIntensity(float partialTick) {
            return Mth.lerp(partialTick, this.prevIntensity, this.intensity);
        }

        public float getMesocycloneStrength() {
            return this.mesocycloneStrength;
        }

        public float getInterpMesocycloneStrength(float partialTick) {
            return Mth.lerp(partialTick, this.prevMesocycloneStrength, this.mesocycloneStrength);
        }

        public float getRainIntensity() {
            return this.rainIntensity;
        }

        public float getInterpRainIntensity(float partialTick) {
            return Mth.lerp(partialTick, this.prevRainIntensity, this.rainIntensity);
        }

        public boolean hasTornado() {
            return this.hasTornado;
        }

        public int getTornadoScaleLevel() {
            return this.tornadoScaleLevel;
        }

        public TornadoScale getTornadoScale() {
            if (!this.hasTornado || this.tornadoScaleLevel < 0) {
                return null;
            }
            return TornadoScale.byLevel(this.tornadoScaleLevel);
        }

        public float getMoveDirX() {
            return this.moveDirX;
        }

        public float getMoveDirZ() {
            return this.moveDirZ;
        }

        public float getRotationAngle() {
            return this.rotationAngle;
        }

        public float getInterpRotationAngle(float partialTick) {
            return Mth.lerp(partialTick, this.prevRotationAngle, this.rotationAngle);
        }
    }

    private static final Map<Integer, TrackedStorm> TRACKED = new HashMap<>();
    private static volatile List<TrackedStorm> snapshot = Collections.emptyList();

    private ClientStormTracker() {}

    public static synchronized void updateFromServer(List<StormSyncPacket.StormSummary> list) {
        if (list.isEmpty()) {
            if (!TRACKED.isEmpty()) {
                TRACKED.clear();
                snapshot = Collections.emptyList();
            }
            return;
        }
        Map<Integer, TrackedStorm> next = new HashMap<>(list.size());
        for (StormSyncPacket.StormSummary s : list) {
            TrackedStorm existing = TRACKED.get(s.id());
            if (existing != null) {
                existing.update(s);
                next.put(s.id(), existing);
            } else {
                next.put(s.id(), new TrackedStorm(s));
            }
        }
        TRACKED.clear();
        TRACKED.putAll(next);
        snapshot = List.copyOf(TRACKED.values());
    }

    public static synchronized void clientTick() {
        for (TrackedStorm tracked : TRACKED.values()) {
            tracked.tickClient();
        }
    }

    public static List<TrackedStorm> getActiveStorms() {
        return snapshot;
    }

    public static TrackedStorm getById(int id) {
        List<TrackedStorm> list = snapshot;
        for (int i = 0; i < list.size(); i++) {
            TrackedStorm s = list.get(i);
            if (s.id == id) return s;
        }
        return null;
    }

    public static synchronized void clear() {
        TRACKED.clear();
        snapshot = Collections.emptyList();
    }
}
