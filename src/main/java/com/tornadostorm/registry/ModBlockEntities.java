package com.tornadostorm.registry;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.block.WeatherRadarBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModBlockEntities {

    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, TornadoStormMod.MOD_ID);

    public static final RegistryObject<BlockEntityType<WeatherRadarBlockEntity>> WEATHER_RADAR =
            BLOCK_ENTITIES.register("weather_radar", () ->
                    BlockEntityType.Builder.of(WeatherRadarBlockEntity::new, ModBlocks.WEATHER_RADAR.get()).build(null));

    private ModBlockEntities() {}

    public static void register(IEventBus eventBus) {
        BLOCK_ENTITIES.register(eventBus);
    }
}
