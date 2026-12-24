package com.tornadostorm;

import com.tornadostorm.command.TornadoCommand;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.network.ModNetwork;
import com.tornadostorm.network.TornadoSkySyncPacket;
import com.tornadostorm.registry.ModEntities;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Mod(TornadoStormMod.MOD_ID)
public class TornadoStormMod {

    public static final String MOD_ID = "tornadostorm";

    private final Map<ResourceKey<Level>, Boolean> hadTornadoesLastSync = new HashMap<>();

    public TornadoStormMod() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        ModEntities.register(modEventBus);
        modEventBus.addListener(this::onCommonSetup);
        MinecraftForge.EVENT_BUS.register(this);
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            ModNetwork.register();
            // Validate forced chunks on server startup so no orphaned tickets remain if a tornado expired
            ForgeChunkManager.setForcedChunkLoadingCallback(MOD_ID, (level, ticketHelper) -> {
                ticketHelper.getEntityTickets().forEach((uuid, chunks) -> {
                    Entity entity = level.getEntity(uuid);
                    if (!(entity instanceof TornadoEntity) || !entity.isAlive()) {
                        ticketHelper.removeAllTickets(uuid);
                    }
                });
            });
        });
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        TornadoCommand.register(event.getDispatcher());
    }

    @SubscribeEvent
    public void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ModNetwork.sendToPlayer(player, new TornadoSkySyncPacket(Collections.emptyList()));
        }
    }

    /**
     * Broadcasts lightweight tornado coordinates/scales to every player in the dimension
     * every 5 ticks using indexed EntityType lookup (avoids scanning serverLevel.getAllEntities()!).
     */
    @SubscribeEvent
    public void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!(event.level instanceof ServerLevel serverLevel)) return;
        if (serverLevel.players().isEmpty()) return;
        if (serverLevel.getGameTime() % 5 != 0) return;

        List<? extends TornadoEntity> active = serverLevel.getEntities(ModEntities.TORNADO.get(), Entity::isAlive);
        ResourceKey<Level> dim = serverLevel.dimension();
        boolean hadBefore = hadTornadoesLastSync.getOrDefault(dim, false);

        if (active.isEmpty()) {
            if (hadBefore) {
                ModNetwork.sendToDimension(serverLevel, new TornadoSkySyncPacket(Collections.emptyList()));
                hadTornadoesLastSync.put(dim, false);
            }
            return;
        }

        List<TornadoSkySyncPacket.TornadoSummary> summaries = new ArrayList<>(active.size());
        for (int i = 0; i < active.size(); i++) {
            TornadoEntity tornado = active.get(i);
            summaries.add(new TornadoSkySyncPacket.TornadoSummary(
                    tornado.getId(),
                    tornado.getX(),
                    tornado.getY(),
                    tornado.getZ(),
                    tornado.getScale().level,
                    tornado.getAgeTicks(),
                    tornado.getMaxLifetime(),
                    tornado.getFlashTicks(),
                    tornado.getVisualStrength(0.0F)
            ));
        }

        ModNetwork.sendToDimension(serverLevel, new TornadoSkySyncPacket(summaries));
        hadTornadoesLastSync.put(dim, true);
    }
}
