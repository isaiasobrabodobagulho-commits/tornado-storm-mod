package com.tornadostorm.client;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.registry.ModBlockEntities;
import com.tornadostorm.registry.ModEntities;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = TornadoStormMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientModEvents {

    private ClientModEvents() {}

    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(ModEntities.TORNADO.get(), TornadoRenderer::new);
        event.registerEntityRenderer(ModEntities.DEBRIS_BLOCK.get(), DebrisBlockRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.WEATHER_RADAR.get(), WeatherRadarRenderer::new);
    }
}
