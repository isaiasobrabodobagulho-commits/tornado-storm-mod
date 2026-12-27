package com.tornadostorm.network;

import com.tornadostorm.client.ClientStormTracker;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Synchronizes active atmospheric storm cells (Cumulus, Cumulonimbus, Supercell, Dissipating)
 * across the dimension for long-range sky rendering (950+ blocks) and live Doppler radar displays.
 */
public record StormSyncPacket(List<StormSummary> storms) {

    private static final int MAX_SYNC_STORMS = 64;

    public record StormSummary(
            int id,
            double x,
            double y,
            double z,
            float radius,
            float topHeight,
            int stageId,
            float stageProgress,
            float lifecycleProgress,
            float intensity,
            float mesocycloneStrength,
            float rainIntensity,
            boolean hasTornado,
            int tornadoScaleLevel,
            float moveDirX,
            float moveDirZ,
            float rotationAngle
    ) {}

    public static void encode(StormSyncPacket packet, FriendlyByteBuf buf) {
        int count = Math.min(packet.storms.size(), MAX_SYNC_STORMS);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            StormSummary s = packet.storms.get(i);
            buf.writeVarInt(s.id);
            buf.writeDouble(s.x);
            buf.writeDouble(s.y);
            buf.writeDouble(s.z);
            buf.writeFloat(s.radius);
            buf.writeFloat(s.topHeight);
            buf.writeByte(s.stageId);
            buf.writeFloat(s.stageProgress);
            buf.writeFloat(s.lifecycleProgress);
            buf.writeFloat(s.intensity);
            buf.writeFloat(s.mesocycloneStrength);
            buf.writeFloat(s.rainIntensity);
            buf.writeBoolean(s.hasTornado);
            buf.writeByte(s.tornadoScaleLevel);
            buf.writeFloat(s.moveDirX);
            buf.writeFloat(s.moveDirZ);
            buf.writeFloat(s.rotationAngle);
        }
    }

    public static StormSyncPacket decode(FriendlyByteBuf buf) {
        int rawCount = buf.readVarInt();
        int count = Math.max(0, Math.min(rawCount, MAX_SYNC_STORMS));
        List<StormSummary> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int id = buf.readVarInt();
            double x = buf.readDouble();
            double y = buf.readDouble();
            double z = buf.readDouble();
            float radius = buf.readFloat();
            float topHeight = buf.readFloat();
            int stageId = buf.readByte();
            float stageProgress = buf.readFloat();
            float lifecycleProgress = buf.readFloat();
            float intensity = buf.readFloat();
            float mesocycloneStrength = buf.readFloat();
            float rainIntensity = buf.readFloat();
            boolean hasTornado = buf.readBoolean();
            int tornadoScaleLevel = buf.readByte();
            float moveDirX = buf.readFloat();
            float moveDirZ = buf.readFloat();
            float rotationAngle = buf.readFloat();
            list.add(new StormSummary(
                    id, x, y, z,
                    radius, topHeight,
                    stageId, stageProgress, lifecycleProgress,
                    intensity, mesocycloneStrength, rainIntensity,
                    hasTornado, tornadoScaleLevel,
                    moveDirX, moveDirZ, rotationAngle
            ));
        }
        return new StormSyncPacket(list);
    }

    public static void handle(StormSyncPacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientStormTracker.updateFromServer(packet.storms)
        ));
        ctx.setPacketHandled(true);
    }
}
