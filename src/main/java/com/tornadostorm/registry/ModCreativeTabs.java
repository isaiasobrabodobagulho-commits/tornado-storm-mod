package com.tornadostorm.registry;

import com.tornadostorm.TornadoStormMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

public final class ModCreativeTabs {

    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, TornadoStormMod.MOD_ID);

    public static final RegistryObject<CreativeModeTab> TORNADO_STORM_TAB =
            CREATIVE_MODE_TABS.register("tornado_storm_tab", () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.tornadostorm"))
                    .icon(() -> new ItemStack(ModItems.DOPPLER_RADAR.get()))
                    .displayItems((parameters, output) -> {
                        output.accept(ModItems.WEATHER_RADAR.get());
                        output.accept(ModItems.DOPPLER_RADAR.get());
                    })
                    .build());

    private ModCreativeTabs() {}

    public static void register(IEventBus eventBus) {
        CREATIVE_MODE_TABS.register(eventBus);
    }
}
