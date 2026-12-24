package com.tornadostorm;

import com.tornadostorm.command.TornadoCommand;
import com.tornadostorm.registry.ModEntities;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(TornadoStormMod.MOD_ID)
public class TornadoStormMod {

    public static final String MOD_ID = "tornadostorm";

    public TornadoStormMod() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        ModEntities.register(modEventBus);
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        TornadoCommand.register(event.getDispatcher());
    }
}
