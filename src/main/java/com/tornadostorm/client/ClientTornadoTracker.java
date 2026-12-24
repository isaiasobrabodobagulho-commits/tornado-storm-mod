package com.tornadostorm.client;

import com.tornadostorm.network.TornadoSkySyncPacket;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.util.Mth;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-side tracker of all active tornadoes across the current dimension (up to 600+ blocks away),
 * providing smooth position interpolation for long-range funnel & supercell cloud rendering.
 */
public final class ClientTornadoTracker {

    public static final class TrackedTornado {
        public final int entityId;
        public double prevX, prevY, prevZ;
        public double x, y, z;
        public int scaleLevel;
        public int ageTicks;
        public int maxLifetime;
        public int flashTicks;
        public float visualStrength;
        public long lastUpdateMillis;

        public TrackedTornado(TornadoSkySyncPacket.TornadoSummary s) {
            this.entityId = s.entityId();
            this.prevX = this.x = s.x();
            this.prevY = this.y = s.y();
            this.prevZ = this.z = s.z();
            this.scaleLevel = s.scaleLevel();
            this.ageTicks = s.ageTicks();
            this.maxLifetime = s.maxLifetime();
            this.flashTicks = s.flashTicks();
            this.visualStrength = s.visualStrength();
            this.lastUpdateMillis = System.currentTimeMillis();
        }

        public void update(TornadoSkySyncPacket.TornadoSummary s) {
            this.prevX = this.x;
            this.prevY = this.y;
            this.prevZ = this.z;
            this.x = s.x();
            this.y = s.y();
            this.z = s.z();
            this.scaleLevel = s.scaleLevel();
            this.ageTicks = s.ageTicks();
            this.maxLifetime = s.maxLifetime();
            this.flashTicks = s.flashTicks();
            this.visualStrength = s.visualStrength();
            this.lastUpdateMillis = System.currentTimeMillis();
        }

        public TornadoScale getScale() {
            return TornadoScale.byLevel(this.scaleLevel);
        }

        public double getInterpX(float lerpFrac) {
            return Mth.lerp(lerpFrac, this.prevX, this.x);
        }

        public double getInterpY(float lerpFrac) {
            return Mth.lerp(lerpFrac, this.prevY, this.y);
        }

        public double getInterpZ(float lerpFrac) {
            return Mth.lerp(lerpFrac, this.prevZ, this.z);
        }
    }

    private static final Map<Integer, TrackedTornado> TRACKED = new HashMap<>();

    private ClientTornadoTracker() {}

    public static synchronized void updateFromServer(List<TornadoSkySyncPacket.TornadoSummary> list) {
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
    }

    public static synchronized Collection<TrackedTornado> getActiveTornadoes() {
        return List.copyOf(TRACKED.values());
    }

    public static synchronized void clear() {
        TRACKED.clear();
    }
}
