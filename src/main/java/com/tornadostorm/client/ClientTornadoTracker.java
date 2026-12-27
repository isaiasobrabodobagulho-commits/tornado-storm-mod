package com.tornadostorm.client;

import com.tornadostorm.network.TornadoSkySyncPacket;
import com.tornadostorm.tornado.TornadoScale;
import com.tornadostorm.tornado.TornadoType;
import net.minecraft.util.Mth;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-side tracker of all active tornadoes across the current dimension (up to 950+ blocks away),
 * providing smooth client-tick interpolation (pause-aware, zero sawtooth jitter, zero per-frame allocations).
 */
public final class ClientTornadoTracker {

    public static final class TrackedTornado {
        public final int entityId;
        public double prevX, prevY, prevZ;
        public double x, y, z;
        public double targetX, targetY, targetZ;
        public int scaleLevel;
        public int tornadoTypeId;
        public int serverAgeTicks;
        public float smoothAgeTicks;
        public int maxLifetime;
        public int flashTicks;
        public float visualStrength;
        public float prevVisualStrength;
        public float targetVisualStrength;
        public float prevDescentProgress;
        public float descentProgress;
        public float targetDescentProgress;
        public int parentStormId;

        public TrackedTornado(TornadoSkySyncPacket.TornadoSummary s) {
            this.entityId = s.entityId();
            this.prevX = this.x = this.targetX = s.x();
            this.prevY = this.y = this.targetY = s.y();
            this.prevZ = this.z = this.targetZ = s.z();
            this.scaleLevel = s.scaleLevel();
            this.tornadoTypeId = s.tornadoTypeId();
            this.serverAgeTicks = s.ageTicks();
            this.smoothAgeTicks = s.ageTicks();
            this.maxLifetime = s.maxLifetime();
            this.flashTicks = s.flashTicks();
            this.prevVisualStrength = this.visualStrength = this.targetVisualStrength = s.visualStrength();
            this.prevDescentProgress = this.descentProgress = this.targetDescentProgress = s.descentProgress();
            this.parentStormId = s.parentStormId();
        }

        public void update(TornadoSkySyncPacket.TornadoSummary s) {
            this.targetX = s.x();
            this.targetY = s.y();
            this.targetZ = s.z();
            this.scaleLevel = s.scaleLevel();
            this.tornadoTypeId = s.tornadoTypeId();
            this.serverAgeTicks = s.ageTicks();
            if (Math.abs(this.smoothAgeTicks - s.ageTicks()) > 4.0F) {
                this.smoothAgeTicks = s.ageTicks();
            }
            this.maxLifetime = s.maxLifetime();
            this.flashTicks = Math.max(this.flashTicks, s.flashTicks());
            this.targetVisualStrength = s.visualStrength();
            this.targetDescentProgress = s.descentProgress();
            this.parentStormId = s.parentStormId();
        }

        public void tickClient() {
            this.prevX = this.x;
            this.prevY = this.y;
            this.prevZ = this.z;
            this.x = Mth.lerp(0.28, this.x, this.targetX);
            this.y = Mth.lerp(0.28, this.y, this.targetY);
            this.z = Mth.lerp(0.28, this.z, this.targetZ);

            this.prevVisualStrength = this.visualStrength;
            this.visualStrength = Mth.lerp(0.25F, this.visualStrength, this.targetVisualStrength);

            this.prevDescentProgress = this.descentProgress;
            this.descentProgress = Mth.lerp(0.25F, this.descentProgress, this.targetDescentProgress);

            this.smoothAgeTicks += 1.0F;
            if (this.flashTicks > 0) {
                this.flashTicks--;
            }
        }

        public TornadoScale getScale() {
            return TornadoScale.byLevel(this.scaleLevel);
        }

        public TornadoType getTornadoType() {
            return TornadoType.byId(this.tornadoTypeId);
        }

        public int getParentStormId() {
            return this.parentStormId;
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

        public float getInterpAge(float partialTick) {
            return this.smoothAgeTicks + partialTick;
        }

        public float getInterpDescent(float partialTick) {
            return Mth.lerp(partialTick, this.prevDescentProgress, this.descentProgress);
        }

        public float getInterpVisualStrength(float partialTick) {
            return Mth.lerp(partialTick, this.prevVisualStrength, this.visualStrength);
        }
    }

    private static final Map<Integer, TrackedTornado> TRACKED = new HashMap<>();
    private static volatile List<TrackedTornado> snapshot = Collections.emptyList();

    private ClientTornadoTracker() {}

    public static synchronized void updateFromServer(List<TornadoSkySyncPacket.TornadoSummary> list) {
        if (list.isEmpty()) {
            if (!TRACKED.isEmpty()) {
                TRACKED.clear();
                snapshot = Collections.emptyList();
            }
            return;
        }
        Map<Integer, TrackedTornado> next = new HashMap<>(list.size());
        for (TornadoSkySyncPacket.TornadoSummary s : list) {
            TrackedTornado existing = TRACKED.get(s.entityId());
            if (existing != null) {
                existing.update(s);
                next.put(s.entityId(), existing);
            } else {
                next.put(s.entityId(), new TrackedTornado(s));
            }
        }
        TRACKED.clear();
        TRACKED.putAll(next);
        snapshot = List.copyOf(TRACKED.values());
    }

    public static synchronized void clientTick() {
        for (TrackedTornado tracked : TRACKED.values()) {
            tracked.tickClient();
        }
    }

    public static List<TrackedTornado> getActiveTornadoes() {
        return snapshot;
    }

    public static synchronized void clear() {
        TRACKED.clear();
        snapshot = Collections.emptyList();
    }
}
