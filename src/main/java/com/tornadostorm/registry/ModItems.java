package com.tornadostorm.registry;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.item.DopplerRadarItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModItems {

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, TornadoStormMod.MOD_ID);

    public static final RegistryObject<Item> WEATHER_RADAR =
            ITEMS.register("weather_radar", () -> new BlockItem(ModBlocks.WEATHER_RADAR.get(), new Item.Properties()));

    public static final RegistryObject<Item> DOPPLER_RADAR =
            ITEMS.register("doppler_radar", () -> new DopplerRadarItem(new Item.Properties().stacksTo(1)));

    private ModItems() {}

    public static void register(IEventBus eventBus) {
        ITEMS.register(eventBus);
    }
}
