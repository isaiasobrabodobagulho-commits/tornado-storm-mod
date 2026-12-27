package com.tornadostorm.network;

import com.tornadostorm.client.ClientTornadoTracker;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Lightweight long-range tornado state packet sent to all players in a dimension
 * so supercell clouds and funnels remain visible from 500+ blocks away,
 * even beyond mobile entity render distance.
 */
public record TornadoSkySyncPacket(List<TornadoSummary> tornadoes) {

    private static final int MAX_SYNC_TORNADOES = 64;

    public record TornadoSummary(
            int entityId,
            double x,
            double y,
            double z,
            int scaleLevel,
            int ageTicks,
            int maxLifetime,
            int flashTicks,
            float visualStrength,
            int tornadoTypeId,
            float descentProgress,
            int parentStormId
    ) {}

    public static void encode(TornadoSkySyncPacket packet, FriendlyByteBuf buf) {
        int count = Math.min(packet.tornadoes.size(), MAX_SYNC_TORNADOES);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            TornadoSummary t = packet.tornadoes.get(i);
            buf.writeVarInt(t.entityId);
            buf.writeDouble(t.x);
            buf.writeDouble(t.y);
            buf.writeDouble(t.z);
            buf.writeByte(t.scaleLevel);
            buf.writeVarInt(t.ageTicks);
            buf.writeVarInt(t.maxLifetime);
            buf.writeByte(t.flashTicks);
            buf.writeFloat(t.visualStrength);
            buf.writeByte(t.tornadoTypeId);
            buf.writeFloat(t.descentProgress);
            buf.writeVarInt(t.parentStormId);
        }
    }

    public static TornadoSkySyncPacket decode(FriendlyByteBuf buf) {
        int rawCount = buf.readVarInt();
        int count = Math.max(0, Math.min(rawCount, MAX_SYNC_TORNADOES));
        List<TornadoSummary> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int id = buf.readVarInt();
            double x = buf.readDouble();
            double y = buf.readDouble();
            double z = buf.readDouble();
            int scale = buf.readByte();
            int age = buf.readVarInt();
            int maxLife = buf.readVarInt();
            int flash = buf.readByte();
            float strength = buf.readFloat();
            int typeId = buf.readByte();
            float descent = buf.readFloat();
            int parentStormId = buf.readVarInt();
            list.add(new TornadoSummary(id, x, y, z, scale, age, maxLife, flash, strength, typeId, descent, parentStormId));
        }
        return new TornadoSkySyncPacket(list);
    }

    public static void handle(TornadoSkySyncPacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientTornadoTracker.updateFromServer(packet.tornadoes)
        ));
        ctx.setPacketHandled(true);
    }
}
