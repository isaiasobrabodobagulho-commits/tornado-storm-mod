package com.tornadostorm.registry;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.block.WeatherRadarBlock;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModBlocks {

    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, TornadoStormMod.MOD_ID);

    public static final RegistryObject<Block> WEATHER_RADAR =
            BLOCKS.register("weather_radar", WeatherRadarBlock::new);

    private ModBlocks() {}

    public static void register(IEventBus eventBus) {
        BLOCKS.register(eventBus);
    }
}
