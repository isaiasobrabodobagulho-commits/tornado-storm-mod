package com.tornadostorm;

import com.tornadostorm.command.TornadoCommand;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.network.ModNetwork;
import com.tornadostorm.network.TornadoSkySyncPacket;
import com.tornadostorm.registry.ModEntities;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.world.ForgeChunkManager;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

import java.util.ArrayList;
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

    /**
     * Broadcasts lightweight tornado coordinates/scales to every player in the dimension
     * every 5 ticks so supercell clouds & distant funnels render from 500+ blocks away.
     */
    @SubscribeEvent
    public void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!(event.level instanceof ServerLevel serverLevel)) return;
        if (serverLevel.players().isEmpty()) return;
        if (serverLevel.getGameTime() % 5 != 0) return;

        List<TornadoSkySyncPacket.TornadoSummary> summaries = new ArrayList<>();
        for (Entity entity : serverLevel.getAllEntities()) {
            if (entity instanceof TornadoEntity tornado && tornado.isAlive()) {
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
        }

        ResourceKey<Level> dim = serverLevel.dimension();
        boolean hadBefore = hadTornadoesLastSync.getOrDefault(dim, false);
        if (!summaries.isEmpty() || hadBefore) {
            ModNetwork.sendToDimension(serverLevel, new TornadoSkySyncPacket(summaries));
            hadTornadoesLastSync.put(dim, !summaries.isEmpty());
        }
    }
}
